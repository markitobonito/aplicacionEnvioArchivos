package com.example.myapplication;

public class NativeQuic {
    static {
        try {
            System.loadLibrary("nativequic");
        } catch (Throwable t) {
            t.printStackTrace();
        }
    }

    // Start native QUIC server using cert and key file paths, app files dir and port
    // filesDir is the app's internal files directory where incoming files may be stored before
    // being moved to Downloads by Java if desired.
    public static native int nativeStartServer(String certPath, String keyPath, String filesDir, int port);

    // Stop native server
    public static native void nativeStopServer();

    // Send a file via native QUIC client (returns 0 on success, non-zero on error)
    public static native int nativeSendFile(String ip, int port, String filepath);
}
