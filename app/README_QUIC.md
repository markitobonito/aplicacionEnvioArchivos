Integración msquic para Android (esquema y pasos)

Resumen

Este archivo describe los pasos para integrar msquic (pila QUIC en C) en el proyecto Android y compilar librerías nativas que se enlacen con los stubs JNI ya presentes en `native_quic.cpp`.

Requisitos en tu máquina de desarrollo

- Android NDK r25 (o versión cercana). Ya añadimos `ndkVersion '25.1.8937393'` en `app/build.gradle`.
- CMake (3.22+ recomendado).
- Git.
- Python (para scripts opcionales).
- Visual Studio / toolchain en Windows no es estrictamente necesario — usaremos NDK/CMake para cross-compile.

Estrategia

1) Clonar `msquic` y construirlo para las ABI Android que necesites (armeabi-v7a, arm64-v8a, x86_64). msquic usa CMake; la compilación en Android requiere configurar toolchain NDK.
2) Generar archivos `.so` para cada ABI y copiarlos en `app/src/main/jniLibs/<ABI>/libmsquic.so` (o el nombre que corresponda).
3) Ajustar `CMakeLists.txt` para enlazar con `libmsquic.so` y compilar la librería `nativequic` que usa msquic.
4) Implementar en `native_quic.cpp` las llamadas a la API msquic: iniciar la biblioteca, crear listener
esserver, aceptar flujos, leer filename\0 y escribir a archivo; y cliente: crear conexión, abrir stream, enviar filename\0 + bytes, cerrar stream.

Notas sobre certificados

- Ya colocaste `cert.pem` y `key.pem` en `app/src/main/res/raw/`.
- El servicio Java copia esos ficheros a `getFilesDir()` y pasa las rutas al código nativo. Mantén ese comportamiento. Ambos extremos (el host Python con aioquic y la app Android) deben usar el mismo certificado.

Pasos detallados para compilar msquic (Windows, PowerShell)

1) Clona el repo msquic:

    git clone https://github.com/microsoft/msquic.git
    cd msquic

2) Crea directorios de build por ABI, por ejemplo para arm64:

    md build-android-arm64
    cd build-android-arm64

3) Ejecuta CMake con toolchain del NDK. Ajusta la ruta del NDK (ejemplo):

    $env:ANDROID_NDK_HOME = 'C:/Users/YourUser/AppData/Local/Android/Sdk/ndk/25.1.8937393'
    cmake -G "Ninja" .. -DANDROID_ABI=arm64-v8a -DANDROID_NDK=$env:ANDROID_NDK_HOME -DCMAKE_TOOLCHAIN_FILE=$env:ANDROID_NDK_HOME/build/cmake/android.toolchain.cmake -DCMAKE_BUILD_TYPE=Release -DPLATFORM=android

4) Compila:

    cmake --build . --config Release

5) Localiza las .so generadas (buscar libmsquic or msquic target) y copiarlas a tu proyecto Android:

    copy path\to\libmsquic.so ..\..\AndroidStudioProjects\udp\app\src\main\jniLibs\arm64-v8a\libmsquic.so

Repite para otras ABI si las necesitas.

Integración con el proyecto Android

- Modifica `app/src/main/cpp/CMakeLists.txt` para añadir `find_library` o `add_library` IMPORTED para `libmsquic.so` y enlazar con `nativequic`:

    add_library(msquic SHARED IMPORTED)
    set_target_properties(msquic PROPERTIES IMPORTED_LOCATION ${CMAKE_SOURCE_DIR}/../jniLibs/${ANDROID_ABI}/libmsquic.so)
    target_link_libraries(nativequic msquic ${log-lib})

- Implementa la lógica real en `native_quic.cpp` usando la API msquic.

Pruebas

1) Compila el proyecto Android (`.\gradlew assembleDebug`).
2) Instala la APK en el dispositivo.
3) Inicia el servicio receptor en Android (la app copia certs y arranca _nativeStartServer_). El servidor debe escuchar en el puerto 9999.
4) Ejecuta tu script Python con aioquic (cliente o servidor según prueba) en otro host y verifica que las conexiones QUIC/TLS/ALPN funcionan. Observa logs en `adb logcat` para mensajes nativos.

Siguientes tareas que yo puedo hacer por ti

- Escribir la integración C++ completa que use msquic y mapear las funciones nativas para start/stop/send.
- Probar y depurar TLS handshakes y ALPN (usarás tus `cert.pem`/`key.pem`).
- Añadir progreso/ACKs y robustecer la lógica del servicio.

Si quieres, empiezo ahora a codificar el adaptador msquic en C++ (esto requerirá que ejecutes la compilación msquic y copies las .so a `jniLibs` o que modifiquemos CMake para compilar msquic como parte del proyecto). Dime si quieres que lo haga y si prefieres que intente compilar msquic automáticamente desde el proyecto (más avanzado) o solo preparar los pasos y dejar la compilación local en tu máquina.