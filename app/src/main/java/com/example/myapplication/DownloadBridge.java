package com.example.myapplication;

import android.content.ContentValues;
import android.content.Context;
import android.net.Uri;
import android.os.Build;
import android.os.ParcelFileDescriptor;
import android.provider.MediaStore;
import android.util.Log;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.concurrent.ConcurrentHashMap;

public class DownloadBridge {
    private static final String TAG = "DownloadBridge";
    private static Context appContext;
    // map detached fd -> uri string
    private static final ConcurrentHashMap<Integer, String> fdToUri = new ConcurrentHashMap<>();

    public static void init(Context ctx) {
        appContext = ctx.getApplicationContext();
    }

    // Create a Downloads entry and return a detached native fd for writing.
    // Returns:
    //  >0 = valid fd to write to (native must close it)
    //  -1 = error
    //  -2 = fallback not supported (use native filesDir)
    public static int createDownload(String filename) {
        try {
            if (appContext == null) {
                Log.w(TAG, "createDownload: appContext not initialized");
                return -1;
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ContentValues values = new ContentValues();
                values.put(MediaStore.Downloads.DISPLAY_NAME, filename);
                values.put(MediaStore.Downloads.MIME_TYPE, "application/octet-stream");
                values.put(MediaStore.Downloads.IS_PENDING, 1);

                Uri collection = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
                Uri uri = appContext.getContentResolver().insert(collection, values);
                if (uri == null) {
                    Log.w(TAG, "createDownload: insert returned null");
                    return -1;
                }
                ParcelFileDescriptor pfd = appContext.getContentResolver().openFileDescriptor(uri, "w");
                if (pfd == null) {
                    Log.w(TAG, "createDownload: openFileDescriptor returned null");
                    return -1;
                }
                int fd = pfd.detachFd();
                fdToUri.put(fd, uri.toString());
                Log.i(TAG, "createDownload: detached fd=" + fd + " uri=" + uri.toString());
                return fd;
            } else {
                // legacy: prefer scanner approach; signal native to use filesDir fallback
                Log.i(TAG, "createDownload: running on legacy Android < Q, use filesDir fallback");
                return -2;
            }
        } catch (FileNotFoundException fnf) {
            Log.w(TAG, "createDownload: FileNotFound", fnf);
            return -1;
        } catch (IOException io) {
            Log.w(TAG, "createDownload: IO", io);
            return -1;
        } catch (Throwable t) {
            Log.w(TAG, "createDownload: error", t);
            return -1;
        }
    }

    // Mark a previously created download (by fd) as finished (IS_PENDING=0)
    public static void finalizeDownload(int fd) {
        try {
            String uriStr = fdToUri.remove(fd);
            if (uriStr == null) {
                Log.w(TAG, "finalizeDownload: no uri for fd=" + fd);
                return;
            }
            Uri uri = Uri.parse(uriStr);
            ContentValues done = new ContentValues();
            done.put(MediaStore.Downloads.IS_PENDING, 0);
            appContext.getContentResolver().update(uri, done, null, null);
            Log.i(TAG, "finalizeDownload: finalized " + uriStr);
        } catch (Throwable t) {
            Log.w(TAG, "finalizeDownload: error", t);
        }
    }
}
