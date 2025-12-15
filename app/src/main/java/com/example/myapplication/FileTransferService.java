package com.example.myapplication;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.ContentValues;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.IBinder;
import android.provider.MediaStore;
import android.util.Log;

import androidx.annotation.Nullable;
import androidx.core.app.NotificationCompat;

import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import com.example.myapplication.NativeQuic;
import com.example.myapplication.PeerDbHelper;
import com.example.myapplication.TailscaleClient;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.ServerSocket;
import java.net.Socket;

public class FileTransferService extends Service {

    private static final String CHANNEL_ID = "file_transfer_channel";
    private boolean running = false;
    private ScheduledExecutorService scheduler;

    @Override
    public void onCreate() {
        super.onCreate();
        createNotificationChannel();
        // Start foreground notification immediately (Android requires this before doing work)
        startForeground(1, buildNotification("Receptor iniciado"));

        // Perform heavy initialization (copy certs and start native server) off the main thread
        new Thread(() -> {
            try {
                // initialize download bridge for JNI to create Downloads entries
                DownloadBridge.init(getApplicationContext());

                String certPath = copyRawToFile(R.raw.cert, "cert.pem");
                String keyPath = copyRawToFile(R.raw.key, "key.pem");
                String filesDirPath = getFilesDir().getAbsolutePath();
                int rc = -1;
                try {
                    rc = NativeQuic.nativeStartServer(certPath, keyPath, filesDirPath, 9999);
                    if (rc != 0) {
                        ALOG("Native server returned error: " + rc);
                    } else {
                        ALOG("Native server started (stub returned 0)");
                    }
                } catch (UnsatisfiedLinkError ule) {
                    Log.w("FTService", "Native library not available or failed to load, will start Java TCP fallback", ule);
                } catch (Throwable t) {
                    Log.w("FTService", "Error calling nativeStartServer, will start Java TCP fallback", t);
                }

                // Start Java TCP fallback server so we can receive files while native QUIC isn't implemented.
                // This helps debugging: the fallback listens on the same port (9999) and accepts the filename\0 + bytes protocol.
                new Thread(() -> {
                    try {
                        ALOG("Starting Java TCP fallback server on port 9999");
                        runServer();
                    } catch (Throwable t) {
                        Log.e("FTService", "Java fallback server failed", t);
                    }
                }, "java-tcp-fallback-thread").start();
            } catch (Exception e) {
                Log.e("FTService", "Error starting native server", e);
            }
        }, "native-init-thread").start();

        // schedule periodic peer sync from Tailscale API
        scheduler = Executors.newSingleThreadScheduledExecutor();
        // do an immediate sync and then periodic
        scheduler.scheduleWithFixedDelay(this::syncPeersFromTailscale, 1, 300, TimeUnit.SECONDS);
        // scan internal files dir and move received files to Downloads so user can see them
        scheduler.scheduleWithFixedDelay(this::scanAndMoveFilesToDownloads, 10, 15, TimeUnit.SECONDS);
    }

    private void runServer() {
        running = true;
        final int PORT = 9999;
        try (ServerSocket server = new ServerSocket(PORT)) {
            while (running) {
                Socket s = server.accept();
                try {
                    // Tune accepted socket for higher throughput where possible
                    try { s.setReceiveBufferSize(256 * 1024); } catch (Throwable ignored) {}
                    try { s.setTcpNoDelay(true); } catch (Throwable ignored) {}
                    try { s.setKeepAlive(true); } catch (Throwable ignored) {}
                } catch (Throwable t) {
                    Log.w("FTService", "Failed to tune socket options", t);
                }
                new Thread(() -> handleClient(s)).start();
            }
        } catch (Exception e) {
            Log.e("FTService", "Server error", e);
        }
    }

    private void handleClient(Socket socket) {
        try (Socket s = socket) {
            InputStream in = s.getInputStream();
            // read filename until null
            StringBuilder nameB = new StringBuilder();
            int b;
            while ((b = in.read()) != -1 && b != 0) {
                nameB.append((char) b);
            }
            String filename = nameB.length() > 0 ? nameB.toString() : "archivo_recibido";

            // save to Downloads
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                saveToDownloadsMediaStore(in, filename);
            } else {
                saveToDownloadsLegacy(in, filename);
            }
            ALOG("Received and saved file: " + filename);

        } catch (Exception e) {
            Log.e("FTService", "Client handler error", e);
        }
    }

    private void saveToDownloadsLegacy(InputStream in, String filename) throws Exception {
        File downloads = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
        if (!downloads.exists()) downloads.mkdirs();
        File outFile = new File(downloads, filename);
        try (FileOutputStream fos = new FileOutputStream(outFile)) {
            byte[] buf = new byte[64 * 1024];
            int r;
            while ((r = in.read(buf)) != -1) {
                fos.write(buf, 0, r);
            }
            fos.flush();
        }
    }

    private void saveToDownloadsMediaStore(InputStream in, String filename) throws Exception {
        ContentValues values = new ContentValues();
        values.put(MediaStore.Downloads.DISPLAY_NAME, filename);
        values.put(MediaStore.Downloads.MIME_TYPE, "application/octet-stream");
        values.put(MediaStore.Downloads.IS_PENDING, 1);

        Uri collection = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
        Uri fileUri = getContentResolver().insert(collection, values);
        if (fileUri == null) throw new Exception("No se pudo crear archivo en MediaStore");

        try (java.io.OutputStream out = getContentResolver().openOutputStream(fileUri)) {
            byte[] buf = new byte[64 * 1024];
            int r;
            while ((r = in.read(buf)) != -1) {
                out.write(buf, 0, r);
            }
            out.flush();
        }

        values.clear();
        values.put(MediaStore.Downloads.IS_PENDING, 0);
        getContentResolver().update(fileUri, values, null, null);
    }

    // Periodically scan app internal files directory for files written by native code and move them to Downloads
    private void scanAndMoveFilesToDownloads() {
        try {
            File dir = getFilesDir();
            File[] files = dir.listFiles();
            if (files == null || files.length == 0) return;
            for (File f : files) {
                if (f.isFile()) {
                    ALOG("Found internal file: " + f.getAbsolutePath());
                    String name = f.getName();
                    // Ignore internal files that should not be exposed to the user Downloads
                    if ("cert.pem".equals(name) || "key.pem".equals(name) || "profileInstalled".equals(name)) {
                        ALOG("Ignoring internal file: " + name);
                        continue;
                    }
                    try {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                            // copy into MediaStore Downloads
                            ContentValues values = new ContentValues();
                            values.put(MediaStore.Downloads.DISPLAY_NAME, name);
                            values.put(MediaStore.Downloads.MIME_TYPE, "application/octet-stream");
                            values.put(MediaStore.Downloads.IS_PENDING, 1);

                            Uri collection = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
                            Uri destUri = getContentResolver().insert(collection, values);
                            if (destUri == null) {
                                ALOG("Failed to create MediaStore entry for " + name);
                                continue;
                            }
                            try (InputStream in = new FileInputStream(f);
                                 OutputStream out = getContentResolver().openOutputStream(destUri)) {
                                if (out == null) {
                                    ALOG("Failed to open output stream for MediaStore URI");
                                    continue;
                                }
                                byte[] buf = new byte[64 * 1024];
                                int r;
                                while ((r = in.read(buf)) != -1) out.write(buf, 0, r);
                                out.flush();
                            }
                            ContentValues done = new ContentValues();
                            done.put(MediaStore.Downloads.IS_PENDING, 0);
                            getContentResolver().update(destUri, done, null, null);
                            ALOG("Moved to Downloads via MediaStore: " + name);
                            // delete original
                            f.delete();
                        } else {
                            // Legacy move to external downloads directory
                            File downloads = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
                            if (!downloads.exists()) downloads.mkdirs();
                            File dest = new File(downloads, name);
                            try (InputStream in = new FileInputStream(f);
                                 OutputStream out = new FileOutputStream(dest)) {
                                byte[] buf = new byte[64 * 1024];
                                int r;
                                while ((r = in.read(buf)) != -1) out.write(buf, 0, r);
                                out.flush();
                            }
                            ALOG("Moved to legacy Downloads: " + dest.getAbsolutePath());
                            f.delete();
                        }
                    } catch (Exception ex) {
                        Log.w("FTService", "Error moving file to Downloads: " + f.getAbsolutePath(), ex);
                    }
                }
            }
        } catch (Throwable t) {
            Log.w("FTService", "Error scanning files dir", t);
        }
    }

    private Notification buildNotification(String text) {
        return new NotificationCompat.Builder(this, CHANNEL_ID)
                .setContentTitle("Receptor de archivos")
                .setContentText(text)
                .setSmallIcon(android.R.drawable.stat_sys_download)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .build();
    }

    private void createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel ch = new NotificationChannel(CHANNEL_ID, "Receptor de archivos", NotificationManager.IMPORTANCE_LOW);
            NotificationManager nm = getSystemService(NotificationManager.class);
            if (nm != null) nm.createNotificationChannel(ch);
        }
    }

    private String copyRawToFile(int rawResId, String outName) throws Exception {
        try (InputStream in = getResources().openRawResource(rawResId)) {
            File out = new File(getFilesDir(), outName);
            try (OutputStream os = new FileOutputStream(out)) {
                byte[] buf = new byte[8192];
                int r;
                while ((r = in.read(buf)) != -1) os.write(buf, 0, r);
                os.flush();
            }
            return out.getAbsolutePath();
        }
    }

    private void ALOG(String s) { Log.i("FTService", s); }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        return START_STICKY;
    }

    @Nullable
    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onDestroy() {
        // stop scheduler
        if (scheduler != null) scheduler.shutdownNow();
        // stop native server if present
        try {
            NativeQuic.nativeStopServer();
        } catch (Throwable t) {
            Log.w("FTService", "Error stopping native server", t);
        }
        running = false;
        super.onDestroy();
    }

    private void syncPeersFromTailscale() {
        try {
            // Hardcoded API key and tailnet for test env; replace tailnet placeholder
            final String TAILSCALE_API_KEY = "tskey-api-kHbb2N391v11CNTRL-zshXmfRoGn1G8s3YSs32o1r4gzopSSHC";
            final String TAILNET = "nash2207@hotmail.com";
            TailscaleClient client = new TailscaleClient();
            List<String> ips = client.fetchPeers(TAILSCALE_API_KEY, TAILNET);
            PeerDbHelper db = new PeerDbHelper(getApplicationContext());
            long now = System.currentTimeMillis();
            for (String ip : ips) {
                db.upsertPeer(ip, now);
            }
            ALOG("Synced peers: " + ips.size());
        } catch (Throwable t) {
            Log.w("FTService", "Error syncing peers", t);
        }
    }
}
