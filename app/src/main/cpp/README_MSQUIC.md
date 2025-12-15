MSQuic build and integration notes

This project contains JNI stubs for a QUIC-based file transfer using a native QUIC stack (msquic).
The native functions are currently stubs; to enable full QUIC support you must build or obtain a
prebuilt msquic library for Android and link it when building the `nativequic` library.

High-level steps (summary)

1. Build msquic for Android ABIs you need (arm64-v8a, armeabi-v7a, x86_64, etc.). See msquic repo for latest instructions:
   https://github.com/microsoft/msquic

   Example (arm64) abbreviated:

   - Install prerequisites (Android NDK r25+, cmake, ninja).
   - Clone msquic:
     git clone https://github.com/microsoft/msquic.git
     cd msquic
   - Create an out-of-source build directory, configure for Android/arm64 and build:
     mkdir build && cd build
     cmake -G Ninja -DPLATFORM=Android -DANDROID_ABI=arm64-v8a -DANDROID_NDK=/path/to/android-ndk -DCMAKE_BUILD_TYPE=Release ..
     ninja
   - The build will produce libmsquic.a or libmsquic.so plus headers under a staging directory (refer to msquic docs).

2. Install the built library and headers into a path you control, for example:

   /path/to/msquic-install/
     include/        <-- msquic headers (msquic.h, etc.)
     lib/            <-- libmsquic.a or libmsquic.so

3. Build the Android app native library pointing to MSQUIC_ROOT:

   - From your project's `app/src/main/cpp` (or project root), configure CMake with -DMSQUIC_ROOT:

     cmake -DMSQUIC_ROOT=/path/to/msquic-install -DANDROID_ABI=arm64-v8a -DCMAKE_TOOLCHAIN_FILE=/path/to/ndk/build/cmake/android.toolchain.cmake -DANDROID_NATIVE_API_LEVEL=21 -DCMAKE_BUILD_TYPE=Release <other args>

   - When using Gradle/Android Studio, you can adapt `externalNativeBuild` configuration to pass MSQUIC_ROOT or set CMake cache entry in `gradle.properties`.

4. Implement stream handling callbacks in `native_quic.cpp`:

   - Use msquic APIs to create a listener, accept connections, and register a callback for stream events.
   - For each incoming stream, read bytes until you encounter a 0x00 (NUL) byte. The bytes before NUL are the UTF-8 filename.
   - Create a file in Android's Downloads directory (use JNI to call Java helper if you need MediaStore interop on Android Q+). Write subsequent chunks to the file and fsync/close when end_stream is observed.
   - Use the ALPN value "quic-file" so the Python aioquic client (which uses alpn_protocols=["quic-file"]) will connect correctly.

Notes about TLS and certificates

- The Python server/client uses a certificate and key loaded from cert.pem/key.pem. The native server must load the same cert/key pair.
- msquic requires a platform-compatible certificate provider; check MSQUIC docs for `MsQuicConfigurationSetCredentialConfig` usage.

Testing

- After building and installing the app with the native msquic-enabled binary, test with your Python aioquic client. The protocol expected is:
  - Client opens a stream
  - Client sends filename bytes (UTF-8) followed by a NUL (0x00)
  - Client sends file bytes until end_stream
  - Server writes to Downloads and closes the file on end_stream

Troubleshooting

- If native library fails to load at runtime, the Java code will fallback to the Java TCP server for testing. Check `logcat` for "msquic not enabled" logs.
- If you get TLS issues, verify the certificate paths and that msquic is provided the certificate in the format it expects.

If you want, I can:
- Produce a more detailed msquic-based C++ implementation (callbacks, stream parser) ready to link, but I cannot build msquic binaries here; you'll need to build/link msquic locally or provide prebuilt binaries.
- Alternatively, I can implement a pure-Java QUIC-like test harness (not real QUIC) for functional testing, but that won't interoperate with aioquic.

Tell me which path you prefer and I will generate the next patch: (A) produce full detailed C++ server code for msquic callbacks (you'll build msquic locally), or (B) add a small Java-based QUIC-mock client/server for end-to-end functional tests (not real QUIC), or (C) give step-by-step commands tailored to your machine to build msquic and integrate it with this project.
