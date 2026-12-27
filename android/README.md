# TGPlusDrive · Android

App nativa (Kotlin + Jetpack Compose) con la **misma apariencia que la versión
de PC**. Ya no usa datos de ejemplo: se conecta a Telegram con **TDLib** (el
motor oficial), lee el índice real de los Mensajes guardados y lo escribe cuando
cambias algo, compartiendo los cambios con el PC.

| Claro | Oscuro | Selección |
|---|---|---|
| ![](../docs/screenshots/android-light.png) | ![](../docs/screenshots/android-dark.png) | ![](../docs/screenshots/android-selection.png) |

*(Capturas del emulador Pixel 10 Pro; el tema y el acento se cambian en Ajustes.)*

## Abrir

Con Android Studio: `File → Open…` y elige esta carpeta (`android/`).

Por línea de comandos (Windows):

```powershell
cd android
$env:JAVA_HOME = 'C:\Program Files\Android\Android Studio\jbr'
.\gradlew.bat assembleDebug
```

El APK queda en `app\build\outputs\apk\debug\app-debug.apk`. Para instalarlo:

```powershell
adb install -r app\build\outputs\apk\debug\app-debug.apk
```

`local.properties` (ruta del SDK) **no** se versiona: Android Studio lo crea solo.

## Compilar release firmado

Los APK de release usan una clave de publicación propia que **no** se versiona.
Crea `android/keystore.properties` (ignorado por Git) apuntando a la clave:

```properties
storeFile=C:/Users/Usuario/.android/tgplusdrive-release.p12
storePassword=...
keyAlias=tgplusdrive
keyPassword=...
```

Y compila los splits de ABI configurados (`armeabi-v7a` y `arm64-v8a` para
teléfonos, `x86_64` para emulador) más el APK universal:

```powershell
cd android
$env:JAVA_HOME = 'C:\Program Files\Android\Android Studio\jbr'
.\gradlew.bat assembleRelease --no-daemon
```

Salidas:

- `app\build\outputs\apk\release\app-armeabi-v7a-release.apk`
- `app\build\outputs\apk\release\app-arm64-v8a-release.apk`
- `app\build\outputs\apk\release\app-x86_64-release.apk`
- `app\build\outputs\apk\release\app-universal-release.apk`

TDLib debe compilarse con `-ApiLevel 23` (Android 6.0, el `minSdk` actual) para
cada ABI; las librerías nativas no se versionan.

Guarda una copia segura de la clave y sus contraseñas: sin ella no se pueden
firmar actualizaciones que se instalen encima de la versión publicada. En este
equipo la clave está en `%USERPROFILE%\.android\tgplusdrive-release.p12` y sus
datos en `%USERPROFILE%\.android\tgplusdrive-release.properties` (fuera del
repositorio).

## TDLib (motor de Telegram)

Las librerías nativas (`libtdjson.so` y el puente `libtdjsonjni.so`) **no están
en el repositorio**: pesan ~34 MB por ABI y se generan con un script. Sin ellas
la app arranca, pero al guardar las claves muestra «No se pudo cargar TDLib».

### Qué hace falta (una sola vez)

| Pieza | De dónde | Nota |
|---|---|---|
| NDK r27c | `dl.google.com/android/repository/android-ndk-r27c-windows.zip` | ~780 MB |
| CMake 3.30 + Ninja | cmake.org / ninja-build.org | también valen los de Android Studio |
| Fuentes de TDLib | `git clone --depth 1 https://github.com/tdlib/td.git` | ~1.8.x |
| OpenSSL para Android | `git clone --depth 1 https://github.com/KDAB/android_openssl.git` | rama `ssl_3` |
| Compilador de host | [llvm-mingw](https://github.com/mstorsjo/llvm-mingw/releases) (ucrt-x86_64) | para las herramientas que generan código |
| gperf | paquetes MSYS2 `msys/gperf` + `msys/gcc-libs` | `usr/bin/gperf.exe` |

### Compilar

```powershell
$b = 'C:\Users\Yo\tdlib-build'

# 1) Generar las fuentes de TDLib (herramientas que corren en el PC)
.\scripts\build-tdlib.ps1 -GenerateOnly `
  -Ndk "$b\android-ndk-r27c" -TdSource "$b\td" `
  -HostCc "$b\llvm-mingw\bin\x86_64-w64-mingw32-clang.exe" `
  -HostCxx "$b\llvm-mingw\bin\x86_64-w64-mingw32-clang++.exe" `
  -Gperf "$b\gperf\usr\bin\gperf.exe" `
  -CMake "$b\cmake\bin\cmake.exe" -Ninja "$b\ninja\ninja.exe" -BuildDir $b

# 2) Compilar por ABI (x86_64 = emulador, arm64-v8a = teléfonos)
.\scripts\build-tdlib.ps1 -Abi arm64-v8a `
  -Ndk "$b\android-ndk-r27c" -TdSource "$b\td" -OpenSsl "$b\android_openssl\ssl_3" `
  -CMake "$b\cmake\bin\cmake.exe" -Ninja "$b\ninja\ninja.exe" -BuildDir $b
```

Los `.so` quedan en `app/src/main/jniLibs/<abi>/` y Gradle los empaqueta solos.
El script quita los símbolos (si no, el `.so` pasa de 500 MB) y enlaza con
`-Wl,-z,max-page-size=16384` para que sea compatible con páginas de 16 KB.

Detalles que ya están resueltos en el script y conviene no repetir:

- TDLib genera parte de su código con programas de host; sin el paso 1 el
  enlace falla con `mime_type_to_extension.cpp: no such file`.
- `gperf` es obligatorio para ese paso (paquete de MSYS2; necesita sus DLL).
- El enlazador de llvm-mingw no acepta `-Wl,--exclude-libs,ALL`; el script
  aplica un parche **local** a `CMake/TdSetUpCompiler.cmake` de las fuentes.
- El puente JNI se enlaza con `-static-libstdc++` para no arrastrar
  `libc++_shared.so`.
- `libtdjson.so` sale en la **raíz** de `build-<abi>/` (no en `tdjson/`).
- El puente `tdjson_jni.cpp` copia el JSON a un `std::string` para añadir el
  terminador `\0` que `td_json_client_*` necesita (sin él TDLib ignora las
  peticiones y la app se queda en «Conectando con Telegram…»).
- Destruir TDLib (`td_json_client_destroy`) mientras el hilo de recepción sigue
  en `receive()` provoca `LOG(FATAL)` / SIGABRT. `TdClient` espera a que el bucle
  salga antes de destruir y serializa los cierres con un `Mutex`.
- En una sesión recién iniciada, `searchChatMessages`/`getChatHistory` para los
  Mensajes guardados fallan con `Chat not found` hasta llamar a
  `createPrivateChat { user_id = miId, force = true }`. Además, en Mensajes
  guardados no se puede usar `topic_id = messageTopicThread`.
- Los IDs de mensaje de TDLib son `server_id << 20`; la VFS y el índice guardan
  IDs de servidor (como el PC) y se convierten al llamar a TDLib o al leer sus
  respuestas. `sendMessage` necesita JSON `null` explícito en campos anulables
  (si no, la petición se ignora o falla).

## Qué se puede probar

- **Login real**: claves `api_id`/`api_hash` (se guardan cifradas con Android
  Keystore y no se vuelven a pedir), teléfono con código o QR, y contraseña de
  dos pasos. Con claves guardadas pero sin sesión aparece «Usar otras
  credenciales».
- **Tu unidad de verdad**: lee `tgplusdrive-index.json` de Mensajes guardados y
  muestra las mismas carpetas y archivos que el PC, con las carpetas primero
  (la del respaldo automático anclada) y luego por fecha. El botón de nube en la
  barra superior sincroniza con Telegram, y la app también lo hace sola al volver
  a ella y cada 30 s mientras está visible: adopta el índice más nuevo (por
  ejemplo, los cambios del PC) o sube/fusiona el local si hay cambios propios.
  En Mensajes guardados queda **un solo índice**: al subir se borran los
  mensajes de índice anteriores.
- Rejilla de carpetas y archivos con los colores e iconos del PC y
  **miniaturas** reales para imágenes, videos (y PDF si Telegram las genera), con
  el icono como respaldo. Si Telegram no generó miniatura de un video (MKV), se
  extrae un fotograma por streaming; si el códec no lo decodifica el sistema
  (p. ej. HEVC 10 bits), se usa libVLC como respaldo.
- Barra inferior: Mi unidad, Recientes, Destacados, Papelera y Ajustes.
- Selección: pulsación larga en una tarjeta → barra flotante **opaca**
  (descargar, destacar, renombrar, papelera, cerrar).
- **Operaciones**: crear carpeta, subir archivo (normal y dividido en partes
  como el PC), renombrar, mover, destacar, mover a papelera, restaurar y borrar
  definitivamente (esto último borra también los mensajes de Telegram).
- **Transferencias**: panel con progreso; botón **Detener** para cancelar
  subidas o descargas (una subida cancelada limpia sus mensajes temporales).
  Las subidas se encolan en `files/upload_queue.json` y las procesa
  **WorkManager** en primer plano con notificación. Los archivos grandes que se
  dividen en partes **no se copian enteros**: se leen del selector SAF por
  partes y solo se guarda en `files/pending_uploads/` el trozo de la parte en
  curso (pico de espacio = una parte de 1.5 GiB), así que caben aunque quede
  poco espacio libre. Los archivos pequeños sí se copian a `pending_uploads/`
  con comprobación previa de espacio. Si cierras la app a la fuerza y la vuelves
  a abrir, la cola sigue: se limpian mensajes huérfanos/temporales del intento
  anterior y la subida se reanuda sola o se puede descartar.
- **Vistas**: abrir imagen con zoom, **video y audio con libVLC** usando el
  servidor local con `Range` (`MediaStreamServer`): se reproduce y se hace seek
  sin descargar el archivo completo (también archivos divididos en partes),
  cancelando las descargas parciales y **borrando la caché local del archivo**
  al cerrar el visor (no se acumulan GB de videos vistos). El reproductor tiene
  selector de **pistas de audio**, **subtítulos** (con «Desactivados») y
  **pantalla completa** (horizontal, sin barras; Atrás sale primero). Texto en
  pantalla y PDF/otros con una app externa.
- **Descargar**: al pulsar Descargar (selección, menú o visor) o al tocar un
  archivo que no se puede previsualizar, se elige primero la **carpeta de
  destino** con el selector de Android; se conservan las subcarpetas y se
  sobrescriben archivos con el mismo nombre. La escritura va **directa al
  destino** por ventanas de 8 MiB de TDLib: primero a un documento temporal y,
  al completar y comprobar el tamaño, se renombra al nombre final. No se copia
  el archivo entero a la caché de la app, así que los archivos grandes o
  divididos necesitan poco espacio extra y la caché queda vacía; cancelar o
  fallar borra el temporal y lo descargado. El progreso no llega a «Listo»
  hasta que el archivo está realmente en la carpeta elegida.
- **Tipos de archivo**: cada tarjeta muestra una insignia con la extensión en la
  esquina de la miniatura, con los mismos colores que el PC (rosa video,
  violeta audio, esmeralda imagen, ámbar archivo/comprimido, azul documento,
  cian código).
- **Respaldo automático del PC**: la carpeta anclada se distingue, muestra un
  aviso al abrirla y está protegida (no se puede mover, renombrar, mandar a
  papelera ni borrar). Borrar un archivo dentro pide dos confirmaciones y lo
  añade a `skipped` (con opción de reincluirlo).
- **Respaldo automático del teléfono (carpeta SAF)**: en Configuración → Respaldo
  y almacenamiento eliges una carpeta del teléfono; se espeja a una carpeta raíz
  propia en la VFS y se sube lo nuevo o cambiado. Lo que borres en el teléfono
  **no** se borra de Telegram. Se puede pausar/reanudar, reiniciar omitidos y
  corre al volver a la app y con un trabajo periódico de 15 min. La raíz activa
  se protege igual que la del PC (dos confirmaciones para borrar archivos).
- **Lápidas**: un borrado definitivo en el PC o en el teléfono deja una lápida
  en el índice y el otro dispositivo no lo resucita al sincronizar (se podan a
  los 90 días).
- **Respaldos desactivados**: si desactivas un respaldo, su carpeta raíz queda
  gris con la etiqueta «Desconectado» y se puede renombrar, mover, mandar a
  papelera o borrar como cualquier carpeta; solo las raíces activas están
  protegidas.
- Buscador tolerante a tildes y mayúsculas.
- Configuración (llave de la barra superior): **Cuenta y credenciales** (claves
  enmascaradas, Reemplazar y Eliminar; eliminar cierra la sesión y pide las
  claves otra vez), **Apariencia** (tema claro/oscuro y las **diez paletas**),
  **Respaldo y almacenamiento** (sincronizar índice, respaldos PC/teléfono y
  liberar caché local), **Cuenta** (cerrar sesión) y **Acerca de** (apoyar el
  proyecto). El tema y el acento se recuerdan al cerrar la app.
- Botón **Atrás** del teléfono: quita la selección, limpia el buscador, sube de
  carpeta o vuelve a Mi unidad; solo sale de la app cuando ya estás en la raíz.

Versión estable **1.1.0** con APK firmado publicado en GitHub Releases
(`arm64-v8a` y `x86_64`). Pendiente para paridad total: layout de
tablet/horizontal y ficha de Play Store; detalles del contrato de datos y
límites conocidos en [`../docs/ANDROID.md`](../docs/ANDROID.md).

## Aspecto compartido

Los colores no se copian a mano:

```powershell
npm.cmd run android:tokens   # shared/design-tokens.json -> GdTokens.kt
npm.cmd run android:icons    # Lucide -> Lucide.kt
```

`android:tokens` también valida que `src/renderer/src/styles.css` y
`ACCENT_PALETTES` sigan coincidiendo con el JSON. Si alguien cambia un color en
el PC y no en los tokens, el comando falla.

## Requisitos

- Android Studio (incluye el JDK 21 en `jbr`).
- SDK de Android 36 (`platforms;android-36`) y Build-Tools 36.
- Android 8.0 (API 26) o superior en el teléfono.

## Siguiente paso

Layout de tablet/horizontal con el sidebar del PC, ficha de Play Store y pulido
de casos límite en equipos reales (fabricantes que restringen trabajos en
segundo plano).
