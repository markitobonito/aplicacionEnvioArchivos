/*
 * native_quic.cpp
 *
 * JNI glue and skeleton for integrating a native QUIC stack (msquic/quiche/picoquic) on Android.
 *
 * Current status: functions are stubs that return a non-zero error when msquic is not linked.
 * The Java side contains a TCP fallback for development. To add full QUIC support you must
 * build or provide a native QUIC library and link it via CMake (see README_MSQUIC.md).
 */

#include <jni.h>
#include <string>
#include <android/log.h>
#include <unistd.h>
#include <fcntl.h>
#include <stdio.h>
#include <vector>
#include <mutex>
#include <condition_variable>
#include <cstring>
#include <cstdlib>

#define LOG_TAG "nativequic"
#define ALOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define ALOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

// If you build and link msquic, define MSQUIC_ENABLED in your CMake configuration.
#ifdef MSQUIC_ENABLED
#include "msquic.h"

// File-scope msquic globals so callbacks can access them
static const QUIC_API_TABLE* MsQuic = nullptr;
static HQUIC Registration = nullptr;
static HQUIC Configuration = nullptr;
static HQUIC Listener = nullptr;
static char* ListenerFilesDir = nullptr;

struct StreamContext {
    FILE* fp;
    std::string nameBuf;
    bool nameParsed;
    std::string filePath;
    uint64_t received;
    const char* filesDir;
    int downloadFd;
};
#endif

// Helper to construct a file path under the provided filesDir
static std::string make_file_path(const char* filesDir, const std::string& filename) {
    std::string path = filesDir ? filesDir : std::string();
    if (!path.empty()) {
        char last = path.back();
        if (last != '/' && last != '\\') path.push_back('/');
    }
    path += filename;
    return path;
}

extern "C" {

static JavaVM* gJvm = nullptr;

// Cache method/field IDs can be added for performance; we resolve methods on demand here.

JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM* vm, void* reserved) {
    gJvm = vm;
    return JNI_VERSION_1_6;
}

JNIEXPORT jint JNICALL
Java_com_example_myapplication_NativeQuic_nativeStartServer(JNIEnv* env, jclass /*cls*/, jstring certPath, jstring keyPath, jstring filesDir, jint port) {
    const char* cert_c = env->GetStringUTFChars(certPath, nullptr);
    const char* key_c = env->GetStringUTFChars(keyPath, nullptr);
    const char* files_c = env->GetStringUTFChars(filesDir, nullptr);
    ALOGI("nativeStartServer called cert=%s key=%s filesDir=%s port=%d", cert_c ? cert_c : "", key_c ? key_c : "", files_c ? files_c : "", port);

#ifdef MSQUIC_ENABLED
    // Minimal msquic-based listener implementation (starting point).
    // Note: this code is a template and may require small modifications to match the
    // msquic version you build against. It demonstrates the high-level flow.

    // (msquic headers and globals are included at file scope)

    // Registration
    if (Registration == nullptr) {
        QUIC_REGISTRATION_CONFIG regConfig;
        memset(&regConfig, 0, sizeof(regConfig));
        regConfig.AppName = "nativequic";
        regConfig.ExecutionProfile = QUIC_EXECUTION_PROFILE_LOW_LATENCY;
        if (QUIC_FAILED(MsQuic->RegistrationOpen(&regConfig, &Registration))) {
            ALOGE("RegistrationOpen failed");
            MsQuicClose(MsQuic);
            MsQuic = nullptr;
            if (cert_c) env->ReleaseStringUTFChars(certPath, cert_c);
            if (key_c) env->ReleaseStringUTFChars(keyPath, key_c);
            if (files_c) env->ReleaseStringUTFChars(filesDir, files_c);
            return -3;
        }
    }

    // ALPN and configuration
    const uint8_t Alpn[] = { 'q','u','i','c','-','f','i','l','e' };
    QUIC_BUFFER alpnBuf;
    alpnBuf.Buffer = (uint8_t*)Alpn;
    alpnBuf.Length = sizeof(Alpn);

    QUIC_SETTINGS Settings;
    memset(&Settings, 0, sizeof(Settings));
    Settings.IsSet.PeerBidiStreamCount = TRUE;
    Settings.PeerBidiStreamCount = 100;

    if (Configuration == nullptr) {
        if (QUIC_FAILED(MsQuic->ConfigurationOpen(Registration, &alpnBuf, 1, &Settings, sizeof(Settings), nullptr, &Configuration))) {
            ALOGE("ConfigurationOpen failed");
            MsQuic->RegistrationClose(Registration);
            MsQuicClose(MsQuic);
            MsQuic = nullptr;
            if (cert_c) env->ReleaseStringUTFChars(certPath, cert_c);
            if (key_c) env->ReleaseStringUTFChars(keyPath, key_c);
            if (files_c) env->ReleaseStringUTFChars(filesDir, files_c);
            return -4;
        }
    }

    // Load TLS credentials from files
    QUIC_CREDENTIAL_CONFIG CredConfig;
    memset(&CredConfig, 0, sizeof(CredConfig));
    CredConfig.Type = QUIC_CREDENTIAL_TYPE_CERTIFICATE_FILE;
    CredConfig.Flags = 0;
    CredConfig.CertificateFile.CertificateFile = const_cast<char*>(cert_c);
    CredConfig.CertificateFile.PrivateKeyFile = const_cast<char*>(key_c);

    if (QUIC_FAILED(MsQuic->ConfigurationLoadCredential(Configuration, &CredConfig))) {
        ALOGE("ConfigurationLoadCredential failed");
        MsQuic->ConfigurationClose(Configuration);
        MsQuic->RegistrationClose(Registration);
        MsQuicClose(MsQuic);
        if (cert_c) env->ReleaseStringUTFChars(certPath, cert_c);
        if (key_c) env->ReleaseStringUTFChars(keyPath, key_c);
        if (files_c) env->ReleaseStringUTFChars(filesDir, files_c);
        return -5;
    }

    // Open listener
    if (Listener == nullptr) {
        // Duplicate filesDir string to pass into listener context
        char* ctxFiles = strdup(files_c ? files_c : "");
        if (QUIC_FAILED(MsQuic->ListenerOpen(Registration, ListenerCallback, (void*)ctxFiles, &Listener))) {
            ALOGE("ListenerOpen failed");
            free(ctxFiles);
            MsQuic->ConfigurationClose(Configuration);
            MsQuic->RegistrationClose(Registration);
            MsQuicClose(MsQuic);
            if (cert_c) env->ReleaseStringUTFChars(certPath, cert_c);
            if (key_c) env->ReleaseStringUTFChars(keyPath, key_c);
            if (files_c) env->ReleaseStringUTFChars(filesDir, files_c);
            return -6;
        }
        // store duplicated filesDir for cleanup
        ListenerFilesDir = ctxFiles;
    }

    // Start listener on 0.0.0.0:port
    QUIC_ADDR addr;
    QuicAddrSetFamily(&addr, QUIC_ADDRESS_FAMILY_INET);
    QuicAddrSetPort(&addr, (uint16_t)port);

    if (QUIC_FAILED(MsQuic->ListenerStart(Listener, &addr))) {
        ALOGE("ListenerStart failed");
        MsQuic->ListenerClose(Listener);
        MsQuic->ConfigurationClose(Configuration);
        MsQuic->RegistrationClose(Registration);
        MsQuicClose(MsQuic);
        if (cert_c) env->ReleaseStringUTFChars(certPath, cert_c);
        if (key_c) env->ReleaseStringUTFChars(keyPath, key_c);
        if (files_c) env->ReleaseStringUTFChars(filesDir, files_c);
        return -7;
    }

    ALOGI("msquic listener started on port %d", port);
    if (cert_c) env->ReleaseStringUTFChars(certPath, cert_c);
    if (key_c) env->ReleaseStringUTFChars(keyPath, key_c);
    if (files_c) env->ReleaseStringUTFChars(filesDir, files_c);
    return 0;
#else
    // msquic not compiled/linked. Return an error code so Java can fallback to TCP.
    ALOGI("nativeStartServer: msquic not enabled in this build");
    if (cert_c) env->ReleaseStringUTFChars(certPath, cert_c);
    if (key_c) env->ReleaseStringUTFChars(keyPath, key_c);
    if (files_c) env->ReleaseStringUTFChars(filesDir, files_c);
    return -1; // indicate not implemented / not available
#endif
}

#ifdef MSQUIC_ENABLED
// Callback implementations
static QUIC_STATUS QUIC_API StreamCallback(HQUIC Stream, void* Context, QUIC_STREAM_EVENT* Event) {
    StreamContext* ctx = (StreamContext*)Context;
    switch (Event->Type) {
        case QUIC_STREAM_EVENT_RECEIVE: {
            for (uint32_t i = 0; i < Event->RECEIVE.BufferCount; ++i) {
                QUIC_BUFFER* B = &Event->RECEIVE.Buffers[i];
                const uint8_t* buf = B->Buffer;
                uint32_t len = (uint32_t)B->Length;
                uint32_t off = 0;
                        if (!ctx->nameParsed) {
                            // Look for NUL
                            for (; off < len; ++off) {
                                if (buf[off] == 0) {
                                    // header end
                                    ctx->nameBuf.append((const char*)buf, off);
                                    ctx->nameParsed = true;
                                    // Try to ask Java for a detached FD to write directly to Downloads
                                    JNIEnv* env = nullptr;
                                    bool attached = false;
                                    if (gJvm->GetEnv((void**)&env, JNI_VERSION_1_6) != JNI_OK) {
                                        if (gJvm->AttachCurrentThread((void**)&env, nullptr) == 0) attached = true;
                                    }
                                    int outFd = -1;
                                    if (env != nullptr) {
                                        jclass cls = env->FindClass("com/example/myapplication/DownloadBridge");
                                        if (cls != nullptr) {
                                            jmethodID mid = env->GetStaticMethodID(cls, "createDownload", "(Ljava/lang/String;)I");
                                            if (mid != nullptr) {
                                                jstring jname = env->NewStringUTF(ctx->nameBuf.c_str());
                                                jint fd = env->CallStaticIntMethod(cls, mid, jname);
                                                env->DeleteLocalRef(jname);
                                                outFd = (int)fd;
                                            }
                                            env->DeleteLocalRef(cls);
                                        }
                                    }
                                    if (attached) gJvm->DetachCurrentThread();

                                    if (outFd > 0) {
                                        // use fdopen on the detached fd
                                        ctx->filePath = std::string("(MediaStore fd)");
                                        ctx->fp = fdopen(outFd, "wb");
                                        if (!ctx->fp) {
                                            ALOGE("fdopen failed for fd=%d", outFd);
                                            close(outFd);
                                            ctx->fp = nullptr;
                                        } else {
                                            ALOGI("Started download -> MediaStore fd=%d name=%s", outFd, ctx->nameBuf.c_str());
                                            ctx->received = 0;
                                            ctx->filePath = "(MediaStore)" + ctx->nameBuf;
                                            ctx->filePath.shrink_to_fit();
                                            ctx->downloadFd = outFd;
                                        }
                                        // store the outFd so we can finalize
                                    } else {
                                        // fallback: write into filesDir
                                        ctx->filePath = make_file_path(ctx->filesDir, ctx->nameBuf);
                                        ctx->fp = fopen(ctx->filePath.c_str(), "wb");
                                        if (ctx->fp == nullptr) {
                                            ALOGE("Failed to open file %s", ctx->filePath.c_str());
                                        } else {
                                            ALOGI("Started download -> %s", ctx->filePath.c_str());
                                        }
                                    }
                                    ++off; // skip NUL
                                    break;
                                }
                            }
                    if (!ctx->nameParsed) {
                        ctx->nameBuf.append((const char*)buf, len);
                        continue;
                    }
                }
                if (ctx->nameParsed && off < len && ctx->fp) {
                    fwrite(buf + off, 1, len - off, ctx->fp);
                    ctx->received += (len - off);
                }
            }
            break;
        }
        case QUIC_STREAM_EVENT_PEER_SEND_SHUTDOWN:
        case QUIC_STREAM_EVENT_SHUTDOWN_COMPLETE: {
            if (ctx && ctx->fp) {
                fflush(ctx->fp);
                fsync(fileno(ctx->fp));
                fclose(ctx->fp);
                ctx->fp = nullptr;
                ALOGI("COMPLETADO -> %s", ctx->filePath.c_str());
            }
            // If we wrote to MediaStore via detached fd, ask Java to finalize (IS_PENDING=0)
            if (ctx && ctx->downloadFd > 0) {
                JNIEnv* env = nullptr;
                bool attached = false;
                if (gJvm->GetEnv((void**)&env, JNI_VERSION_1_6) != JNI_OK) {
                    if (gJvm->AttachCurrentThread((void**)&env, nullptr) == 0) attached = true;
                }
                if (env != nullptr) {
                    jclass cls = env->FindClass("com/example/myapplication/DownloadBridge");
                    if (cls != nullptr) {
                        jmethodID mid = env->GetStaticMethodID(cls, "finalizeDownload", "(I)V");
                        if (mid != nullptr) {
                            env->CallStaticVoidMethod(cls, mid, (jint)ctx->downloadFd);
                        }
                        env->DeleteLocalRef(cls);
                    }
                }
                if (attached) gJvm->DetachCurrentThread();
            }
            // free context
            delete ctx;
            // Detach callback
            MsQuic->SetCallbackHandler(Stream, nullptr, nullptr);
            break;
        }
        default:
            break;
    }
    return QUIC_STATUS_SUCCESS;
}

static QUIC_STATUS QUIC_API ConnectionCallback(HQUIC Connection, void* Context, QUIC_CONNECTION_EVENT* Event) {
    switch (Event->Type) {
        case QUIC_CONNECTION_EVENT_PEER_STREAM_STARTED: {
            HQUIC Stream = Event->PEER_STREAM_STARTED.Stream;
            // allocate context using constructor (std::string must be constructed)
            StreamContext* ctx = new StreamContext();
            ctx->fp = nullptr;
            ctx->nameBuf.clear();
            ctx->nameParsed = false;
            ctx->filePath.clear();
            ctx->received = 0;
            ctx->downloadFd = -1;
            // Context here is the filesDir pointer forwarded from listener
            ctx->filesDir = (const char*)Context;
            MsQuic->SetCallbackHandler(Stream, StreamCallback, ctx);
            MsQuic->StreamStart(Stream, QUIC_STREAM_START_FLAG_NONE);
            break;
        }
        case QUIC_CONNECTION_EVENT_CONNECTED:
            ALOGI("Connection connected");
            break;
        case QUIC_CONNECTION_EVENT_SHUTDOWN_COMPLETE:
            ALOGI("Connection shutdown complete");
            break;
        default:
            break;
    }
    return QUIC_STATUS_SUCCESS;
}

static QUIC_STATUS QUIC_API ListenerCallback(HQUIC ListenerHandle, void* Context, QUIC_LISTENER_EVENT* Event) {
    switch (Event->Type) {
        case QUIC_LISTENER_EVENT_NEW_CONNECTION: {
            HQUIC Connection = Event->NEW_CONNECTION.Connection;
            // Context holds duplicated filesDir
            const char* filesDir = (const char*)Context;
            MsQuic->SetCallbackHandler(Connection, ConnectionCallback, (void*)filesDir);
            MsQuic->ConnectionSetConfiguration(Connection, Configuration);
            break;
        }
        default:
            break;
    }
    return QUIC_STATUS_SUCCESS;
}
#endif

JNIEXPORT void JNICALL
Java_com_example_myapplication_NativeQuic_nativeStopServer(JNIEnv* env, jclass /*cls*/) {
    ALOGI("nativeStopServer called");
#ifdef MSQUIC_ENABLED
    if (Listener) {
        MsQuic->ListenerStop(Listener);
        MsQuic->ListenerClose(Listener);
        Listener = nullptr;
    }
    if (Configuration) {
        MsQuic->ConfigurationClose(Configuration);
        Configuration = nullptr;
    }
    if (Registration) {
        MsQuic->RegistrationClose(Registration);
        Registration = nullptr;
    }
    if (MsQuic) {
        MsQuicClose(MsQuic);
        MsQuic = nullptr;
    }
    if (ListenerFilesDir) {
        free(ListenerFilesDir);
        ListenerFilesDir = nullptr;
    }
    ALOGI("nativeStopServer: msquic cleaned up");
#else
    ALOGI("nativeStopServer: msquic not enabled (noop)");
#endif
}

JNIEXPORT jint JNICALL
Java_com_example_myapplication_NativeQuic_nativeSendFile(JNIEnv* env, jclass /*cls*/, jstring ip, jint port, jstring filepath) {
    const char* ip_c = env->GetStringUTFChars(ip, nullptr);
    const char* path_c = env->GetStringUTFChars(filepath, nullptr);
    ALOGI("nativeSendFile called ip=%s port=%d path=%s", ip_c ? ip_c : "", port, path_c ? path_c : "");

#ifdef MSQUIC_ENABLED
    ALOGI("nativeSendFile: msquic client starting to %s:%d path=%s", ip_c ? ip_c : "", port, path_c ? path_c : "");

    // Client-side context for stream send completion
    struct ClientStreamCtx {
        std::mutex mtx;
        std::condition_variable cv;
        int outstandingSends;
        bool sendFinished;
        HQUIC Stream;
        ClientStreamCtx(): outstandingSends(0), sendFinished(false), Stream(nullptr) {}
    };

    // Stream callback for client to observe SEND_COMPLETE and SHUTDOWN
    auto clientStreamCallback = [](HQUIC Stream, void* Context, QUIC_STREAM_EVENT* Event) -> QUIC_STATUS {
        ClientStreamCtx* cctx = (ClientStreamCtx*)Context;
        switch (Event->Type) {
            case QUIC_STREAM_EVENT_SEND_COMPLETE: {
                std::unique_lock<std::mutex> lk(cctx->mtx);
                cctx->outstandingSends -= 1;
                if (cctx->outstandingSends <= 0 && cctx->sendFinished) {
                    cctx->cv.notify_all();
                }
                break;
            }
            case QUIC_STREAM_EVENT_PEER_SEND_SHUTDOWN:
            case QUIC_STREAM_EVENT_SHUTDOWN_COMPLETE: {
                // nothing special here for client
                break;
            }
            default:
                break;
        }
        return QUIC_STATUS_SUCCESS;
    };

    // Prepare connection
    HQUIC Connection = nullptr;
    if (MsQuic == nullptr) {
        if (QUIC_FAILED(MsQuicOpen2(&MsQuic))) {
            ALOGE("MsQuicOpen2 failed in client");
            if (ip_c) env->ReleaseStringUTFChars(ip, ip_c);
            if (path_c) env->ReleaseStringUTFChars(filepath, path_c);
            return -2;
        }
    }

    if (Registration == nullptr) {
        QUIC_REGISTRATION_CONFIG regConfig;
        memset(&regConfig, 0, sizeof(regConfig));
        regConfig.AppName = "nativequic_client";
        regConfig.ExecutionProfile = QUIC_EXECUTION_PROFILE_LOW_LATENCY;
        if (QUIC_FAILED(MsQuic->RegistrationOpen(&regConfig, &Registration))) {
            ALOGE("RegistrationOpen failed for client");
            if (ip_c) env->ReleaseStringUTFChars(ip, ip_c);
            if (path_c) env->ReleaseStringUTFChars(filepath, path_c);
            return -3;
        }
    }

    if (Configuration == nullptr) {
        // create a client configuration compatible with ALPN "quic-file"
        const uint8_t Alpn[] = { 'q','u','i','c','-','f','i','l','e' };
        QUIC_BUFFER alpnBuf;
        alpnBuf.Buffer = (uint8_t*)Alpn;
        alpnBuf.Length = sizeof(Alpn);
        QUIC_SETTINGS Settings;
        memset(&Settings, 0, sizeof(Settings));
        if (QUIC_FAILED(MsQuic->ConfigurationOpen(Registration, &alpnBuf, 1, &Settings, sizeof(Settings), nullptr, &Configuration))) {
            ALOGE("ConfigurationOpen failed for client");
            if (ip_c) env->ReleaseStringUTFChars(ip, ip_c);
            if (path_c) env->ReleaseStringUTFChars(filepath, path_c);
            return -4;
        }
        // For client we don't need to load server credentials into the config
    }

    // Open connection
    if (QUIC_FAILED(MsQuic->ConnectionOpen(Registration, nullptr, nullptr, &Connection))) {
        ALOGE("ConnectionOpen failed");
        if (ip_c) env->ReleaseStringUTFChars(ip, ip_c);
        if (path_c) env->ReleaseStringUTFChars(filepath, path_c);
        return -5;
    }

    // Start connection to target host:port
    if (QUIC_FAILED(MsQuic->ConnectionStart(Connection, Configuration, QUIC_ADDRESS_FAMILY_UNSPEC, ip_c, (uint16_t)port))) {
        ALOGE("ConnectionStart failed to %s:%d", ip_c, port);
        MsQuic->ConnectionClose(Connection);
        if (ip_c) env->ReleaseStringUTFChars(ip, ip_c);
        if (path_c) env->ReleaseStringUTFChars(filepath, path_c);
        return -6;
    }

    // Open a stream
    HQUIC Stream = nullptr;
    ClientStreamCtx cctx;
    if (QUIC_FAILED(MsQuic->StreamOpen(Connection, QUIC_STREAM_OPEN_FLAG_NONE, (void*)[](HQUIC, void*, QUIC_STREAM_EVENT*)->QUIC_STATUS { return QUIC_STATUS_SUCCESS; }, nullptr, &Stream))) {
        ALOGE("StreamOpen failed");
        MsQuic->ConnectionClose(Connection);
        if (ip_c) env->ReleaseStringUTFChars(ip, ip_c);
        if (path_c) env->ReleaseStringUTFChars(filepath, path_c);
        return -7;
    }

    // Set stream callback that will track send completions
    MsQuic->SetCallbackHandler(Stream, (void*)[](HQUIC s, void* ctx, QUIC_STREAM_EVENT* ev)->QUIC_STATUS {
        return clientStreamCallback(s, (ClientStreamCtx*)ctx, ev);
    }, &cctx);

    // Start stream
    if (QUIC_FAILED(MsQuic->StreamStart(Stream, QUIC_STREAM_START_FLAG_NONE))) {
        ALOGE("StreamStart failed");
        MsQuic->StreamClose(Stream);
        MsQuic->ConnectionClose(Connection);
        if (ip_c) env->ReleaseStringUTFChars(ip, ip_c);
        if (path_c) env->ReleaseStringUTFChars(filepath, path_c);
        return -8;
    }

    // Send filename header (filename + '\0')
    FILE* f = fopen(path_c, "rb");
    if (!f) {
        ALOGE("Failed to open file for sending: %s", path_c);
        MsQuic->StreamClose(Stream);
        MsQuic->ConnectionClose(Connection);
        if (ip_c) env->ReleaseStringUTFChars(ip, ip_c);
        if (path_c) env->ReleaseStringUTFChars(filepath, path_c);
        return -9;
    }

    // extract filename from path
    std::string filename;
    std::string fullpath(path_c);
    size_t pos = fullpath.find_last_of("/\\");
    if (pos != std::string::npos) filename = fullpath.substr(pos + 1); else filename = fullpath;

    QUIC_BUFFER hdrBuf;
    std::string hdr = filename + "\0";
    hdrBuf.Buffer = (uint8_t*)hdr.data();
    hdrBuf.Length = (uint32_t)hdr.size();

    // send header
    {
        ClientStreamCtx* ctx = &cctx;
        std::unique_lock<std::mutex> lk(ctx->mtx);
        ctx->outstandingSends += 1;
    }
    if (QUIC_FAILED(MsQuic->StreamSend(Stream, &hdrBuf, 1, QUIC_SEND_FLAG_NONE, nullptr))) {
        ALOGE("StreamSend header failed");
        fclose(f);
        MsQuic->StreamClose(Stream);
        MsQuic->ConnectionClose(Connection);
        if (ip_c) env->ReleaseStringUTFChars(ip, ip_c);
        if (path_c) env->ReleaseStringUTFChars(filepath, path_c);
        return -10;
    }

    // Send file in chunks
    const size_t CHUNK = 64 * 1024;
    std::vector<uint8_t> buffer(CHUNK);
    bool sendErr = false;
    size_t read;
    while ((read = fread(buffer.data(), 1, CHUNK, f)) > 0) {
        QUIC_BUFFER buf;
        buf.Buffer = buffer.data();
        buf.Length = (uint32_t)read;
        {
            ClientStreamCtx* ctx = &cctx;
            std::unique_lock<std::mutex> lk(ctx->mtx);
            ctx->outstandingSends += 1;
        }
        if (QUIC_FAILED(MsQuic->StreamSend(Stream, &buf, 1, QUIC_SEND_FLAG_NONE, nullptr))) {
            ALOGE("StreamSend chunk failed");
            sendErr = true;
            break;
        }
    }
    fclose(f);
    if (sendErr) {
        MsQuic->StreamClose(Stream);
        MsQuic->ConnectionClose(Connection);
        if (ip_c) env->ReleaseStringUTFChars(ip, ip_c);
        if (path_c) env->ReleaseStringUTFChars(filepath, path_c);
        return -11;
    }

    // send zero-length FIN
    {
        ClientStreamCtx* ctx = &cctx;
        std::unique_lock<std::mutex> lk(ctx->mtx);
        ctx->sendFinished = true;
        ctx->outstandingSends += 1;
    }
    QUIC_BUFFER finBuf;
    finBuf.Buffer = nullptr;
    finBuf.Length = 0;
    if (QUIC_FAILED(MsQuic->StreamSend(Stream, &finBuf, 1, QUIC_SEND_FLAG_FIN, nullptr))) {
        ALOGE("StreamSend FIN failed");
        MsQuic->StreamClose(Stream);
        MsQuic->ConnectionClose(Connection);
        if (ip_c) env->ReleaseStringUTFChars(ip, ip_c);
        if (path_c) env->ReleaseStringUTFChars(filepath, path_c);
        return -12;
    }

    // wait for outstandingSends == 0 and sendFinished true
    {
        ClientStreamCtx* ctx = &cctx;
        std::unique_lock<std::mutex> lk(ctx->mtx);
        ctx->cv.wait_for(lk, std::chrono::seconds(30), [&]{ return ctx->outstandingSends <= 0 && ctx->sendFinished; });
    }

    // Close stream and connection
    MsQuic->StreamClose(Stream);
    MsQuic->ConnectionClose(Connection);
    ALOGI("nativeSendFile: completed send attempt to %s", ip_c);
    if (ip_c) env->ReleaseStringUTFChars(ip, ip_c);
    if (path_c) env->ReleaseStringUTFChars(filepath, path_c);
    return 0;
#else
    ALOGI("nativeSendFile: msquic not enabled in this build");
    if (ip_c) env->ReleaseStringUTFChars(ip, ip_c);
    if (path_c) env->ReleaseStringUTFChars(filepath, path_c);
    return -1;
#endif
}

} // extern "C"
