package com.example.myapplication;

import android.Manifest;
import android.app.Activity;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.OpenableColumns;
import android.view.View;
import android.widget.Button;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.result.ActivityResultCallback;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.util.ArrayList;

public class MainActivity extends AppCompatActivity {

    private static final int REQUEST_PERMS = 1001;
    private Uri selectedUri;
    private String selectedName;

    private ActivityResultLauncher<String[]> pickFileLauncher;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

    Button btnPick = findViewById(R.id.btn_pick_file);
    Button btnSend = findViewById(R.id.btn_send);
    TextView tvSelected = findViewById(R.id.tv_selected);
    TextView tvStatus = findViewById(R.id.tv_status);

        // Start the foreground service automatically when the app launches
        try {
            Intent svc = new Intent(this, FileTransferService.class);
            ContextCompat.startForegroundService(this, svc);
            tvStatus.setText("Estado: receptor iniciado (servicio en primer plano)");
        } catch (Exception e) {
            e.printStackTrace();
        }

        // Use hardcoded API key for testing (provided by user). Replace TAILNET with your tailnet name.
        final String TAILSCALE_API_KEY = "tskey-api-kHbb2N391v11CNTRL-zshXmfRoGn1G8s3YSs32o1r4gzopSSHC";
    final String TAILNET = "nash2207@hotmail.com"; // using provided value for test

        // no manual peer controls: service syncs peers in background

        pickFileLauncher = registerForActivityResult(
                new ActivityResultContracts.OpenDocument(),
                new ActivityResultCallback<Uri>() {
                    @Override
                    public void onActivityResult(Uri uri) {
                        if (uri != null) {
                            selectedUri = uri;
                            selectedName = queryName(uri);
                            tvSelected.setText("Seleccionado: " + selectedName);
                            // persist permission
                            getContentResolver().takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
                        }
                    }
                }
        );

        btnPick.setOnClickListener(v -> {
            if (!hasStoragePermission()) {
                requestStoragePermission();
                return;
            }
            pickFileLauncher.launch(new String[]{"*/*"});
        });

        btnSend.setOnClickListener(v -> {
            if (selectedUri == null) {
                Toast.makeText(this, "Selecciona un archivo primero", Toast.LENGTH_SHORT).show();
                return;
            }
            // peers are taken from DB; no manual entry
            // start sending on background threads
            // copy selected Uri to app cache and call nativeSendFile for each peer
            String localPath = null;
            try {
                localPath = copyUriToCache(selectedUri, selectedName);
            } catch (Exception e) {
                e.printStackTrace();
                Toast.makeText(this, "Error preparando archivo: " + e.getMessage(), Toast.LENGTH_LONG).show();
                return;
            }
            final String pathToSend = localPath;
            // read peers from DB
            PeerDbHelper db = new PeerDbHelper(this);
            java.util.List<String> stored = db.getAllPeers();
            if (stored.isEmpty()) {
                Toast.makeText(this, "No hay peers registrados para enviar", Toast.LENGTH_SHORT).show();
                return;
            }
            for (String ip : stored) {
                new Thread(() -> {
                    try {
                        int rc = NativeQuic.nativeSendFile(ip, 9999, pathToSend);
                        if (rc != 0) {
                            runOnUiThread(() -> Toast.makeText(this, "Error enviando a " + ip + ": codigo " + rc, Toast.LENGTH_LONG).show());
                        }
                    } catch (Throwable t) {
                        t.printStackTrace();
                    }
                }).start();
            }
            Toast.makeText(this, "Envío iniciado a " + stored.size() + " peer(s)", Toast.LENGTH_SHORT).show();
        });
    }

    private boolean hasStoragePermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) return true; // use SAF/MediaStore
        return ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED;
    }

    private void requestStoragePermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) return;
        ActivityCompat.requestPermissions(this, new String[]{Manifest.permission.WRITE_EXTERNAL_STORAGE}, REQUEST_PERMS);
    }

    private String queryName(Uri uri) {
        String name = "archivo";
        try (android.database.Cursor cursor = getContentResolver().query(uri, null, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                int idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (idx >= 0) name = cursor.getString(idx);
            }
        } catch (Exception ignored) {}
        return name;
    }

    private void sendFileToPeer(String ip, Uri uri, String filename) {
        // Deprecated: replaced by native QUIC sender; retained for reference.
    }

    private String copyUriToCache(Uri uri, String filename) throws Exception {
        File out = new File(getCacheDir(), filename);
        try (InputStream in = getContentResolver().openInputStream(uri);
             FileOutputStream os = new FileOutputStream(out)) {
            byte[] buf = new byte[64 * 1024];
            int r;
            while ((r = in.read(buf)) != -1) os.write(buf, 0, r);
            os.flush();
        }
        return out.getAbsolutePath();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions, @NonNull int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQUEST_PERMS) {
            if (grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                Toast.makeText(this, "Permiso concedido", Toast.LENGTH_SHORT).show();
            } else {
                Toast.makeText(this, "Permiso requerido para seleccionar archivos en versiones antiguas", Toast.LENGTH_LONG).show();
            }
        }
    }
    
}