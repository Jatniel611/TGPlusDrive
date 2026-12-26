# TGPlusDrive para Android

App **nativa para teléfonos** con la **misma apariencia que el PC**. No es un
port: Electron no corre en Android y `mpv.exe` tampoco, así que se comparte el
**contrato de datos** y el **sistema de diseño**, no el código de la interfaz.

Estado: **fases 1–2/4 · motor TDLib con lectura y escritura** (carpeta
`android/`). La app pide las claves `api_id`/`api_hash` una vez (cifradas con
Android Keystore), conecta con Telegram (teléfono+código, 2FA o QR), lee el
índice real de Mensajes guardados (`tgplusdrive-index.json`) y lo **escribe**
cuando cambias algo. Ya no hay datos de ejemplo.

Verificado el 25–26/12/2026 en un emulador **Pixel 10 Pro** (Android 16,
1280×2856): APK de depuración, login hasta el formulario de teléfono y QR real,
carga del índice real (carpetas primero y la de respaldo anclada), botón de
sincronizar índice en la barra superior, Configuración completa (credenciales
enmascaradas, tema, paletas, sincronizar, caché local, cuenta y donación), tema
claro y oscuro, las diez paletas (recordadas en `SharedPreferences`), buscador,
navegación por carpetas, botón Atrás, barra de selección opaca, crear carpeta,
renombrar, mover, destacar, papelera/restaurar/borrar definitivamente, subir
archivo, descargar, cancelar transferencias, vista previa de imagen/texto, video
y audio, protección del respaldo automático y **sincronización bidireccional con
el PC** (los cambios del teléfono los adopta el PC y viceversa).
Capturas en `docs/screenshots/android-*.png`.

**Pendiente para paridad total**: streaming por `Range`/libVLC (hoy el video y
el audio se descargan a caché antes de reproducir), subida en segundo plano
(WorkManager/foreground service), respaldo automático de una carpeta del
teléfono (SAF) y fusión fina por nodo si PC y teléfono editan a la vez.

### Trampas de TDLib ya resueltas

1. **Terminador `\0` en JNI**: `td_json_client_*` recibe cadenas C; un
   `ByteArray` de Kotlin no lleva `\0`, TDLib lee más allá del buffer y la
   petición se ignora en silencio (síntoma: «Conectando con Telegram…» para
   siempre). `tdjson_jni.cpp` copia a `std::string` antes de llamar.
2. **`td_json_client_destroy` no se puede llamar mientras el bucle de recepción
   está dentro de `receive`**: TDLib hace `LOG(FATAL)` («Receive is called after
   Client destroy…») y la app aborta con SIGABRT. `TdClient.closeInternal()`
   cancela el bucle, espera a que salga (su timeout es 1 s) en `Dispatchers.IO`
   y solo entonces destruye; además va protegido con un `Mutex` para que el
   auto-reinicio y un borrado de credenciales no cierren a la vez.
3. **`authorizationStateLoggingOut` no es `Closed`**: si se mapea a `Closed`, el
   auto-reinicio de `GdRoot` intenta cerrar/arrancar TDLib en paralelo con el
   `logOut` en curso. Solo `authorizationStateClosed` marca `AuthState.Closed`.
4. **`collectAsState()` necesita `by`**: `val auth = client.auth.collectAsState()`
   deja `auth` como `State<AuthState>`; las comprobaciones `auth is ...` siempre
   son falsas (y Kotlin las acepta como código muerto). Usar
   `val auth by ... collectAsState()` y capturar `val state = auth` para el
   `when`.
5. **Mensajes guardados recién iniciada la sesión**: TDLib todavía no tiene el
   diálogo en memoria/DB y `searchChatMessages`/`getChatHistory` con tu propio
   `id` responden `400 Chat not found`. Antes de buscar hay que llamar a
   `createPrivateChat { user_id = myId, force = true }`; eso crea el chat de
   Mensajes guardados y devuelve su `id`.
6. **`topic_id` en Mensajes guardados**: nunca pasar `messageTopicThread` (TDLib
   responde `Chat doesn't have threads`). Omitir `topic_id` (null) para buscar
   en todo el chat. El índice se encuentra con `query = "TGPlusDrive Index"` y
   `filter = searchMessagesFilterDocument`; si el servidor no lo devuelve, se
   recorre `getChatHistory` como respaldo (hasta 100 páginas).
7. **IDs de mensaje de TDLib**: son `server_id << 20`. La VFS y el índice deben
   guardar **IDs de servidor** (los mismos que el PC): `shl 20` al llamar a
   TDLib (`getMessage`, `deleteMessages`, `editMessageText`, etc.) y `ushr 20`
   al interpretar `updateMessageSendSucceeded` o cualquier respuesta. Si no, los
   borrados/ediciones de lo subido desde Android dan `404 Not Found`.
   `Vfs.normalizeStoredMessageId()` sanea IDs antiguos.
8. **`sendMessage` y nulos**: los campos anulables deben viajar como `null`
   explícito (`JSONObject.NULL`); omitirlos hace que TDLib ignore o rechace la
   petición. Para documentos: `inputFileLocal` +
   `disable_content_type_detection: true` (equivale a `forceDocument` del PC).

---

## 1. Qué se comparte con el PC

| Pieza | PC | Android |
|---|---|---|
| Paletas y colores | `shared/design-tokens.json` → `styles.css` (validado) | `shared/design-tokens.json` → `GdTokens.kt` |
| Iconos | `lucide-react` | mismos trazos convertidos a `ImageVector` (`Lucide.kt`) |
| Logo | `src/renderer/public/logo.png` | `res/drawable-nodpi/logo.png` + iconos de app |
| Índice | `tgplusdrive-index.json` en Mensajes guardados | el mismo, lectura y escritura con revisión |
| Archivos | caption `TGPLUSDRIVE\|id\|nombre\|…` | el mismo, incluido `PART` para divididos |

Generadores (no editar los `.kt` a mano):

```powershell
npm.cmd run android:tokens   # valida el PC y escribe GdTokens.kt
npm.cmd run android:icons    # Lucide -> Lucide.kt
```

`android:tokens` **falla** si `styles.css` o `ACCENT_PALETTES` dejan de coincidir
con el JSON, para que las dos apps no se separen con el tiempo.

## 2. Aspecto

- **Colores**: fondo `#f8fafd` / `#12141a`, superficie `#ffffff` / `#20242b`,
  texto `#1f1f1f` / `#f1f5f9`, y el degradado radial suave del acento.
- **Tarjetas**: radio 16 dp, relleno 12 dp, miniatura de 96 dp, icono de 56 dp,
  nombre a 13 sp y tamaño a 10 sp. Las carpetas usan el acento con relleno al
  28 % (igual que `fill-gd-blue/25` en el PC).
- **Barra de selección**: opaca, con forma de píldora y sombra. Es el arreglo de
  la 1.0.1 del PC; aquí nace ya opaca.
- **Teléfono vertical**: barra inferior (Mi unidad · Recientes · Destacados ·
  Papelera · Ajustes) en vez del sidebar de 240 px.
- **Tablet y horizontal**: pendiente; se replicará el layout del PC
  (sidebar + rejilla).

## 3. Arquitectura prevista

```
  android/
    app/src/main/java/com/tgplusdrive/app/
    ui/                 Compose: pantallas, componentes, tema generado
    data/               modelo, índice local (Room o JSON), repositorio
    telegram/           TDLib: login, mensajes guardados, subida por partes
    media/              proxy HTTP local con Range + libVLC/Media3
    backup/             WorkManager + foreground service
```

- **TDLib** (oficial) para MTProto: login por QR y código, 2FA, subida por
  partes, búsqueda en Mensajes guardados y descarga por `downloadFile`/`getFile`.
  Se enlaza por la interfaz `tdjson` (JNI propio, sin SWIG): el mismo JSON que
  ya usa el PC con GramJS. El streaming por rangos queda pendiente.
- **Credenciales** `api_id`/`api_hash`: identifican a la *aplicación*, no al
  dispositivo, así que pueden ser las mismas del PC. La app las pide una vez y
  las cifra con Android Keystore. Cada dispositivo crea su propia sesión.
  En **Ajustes → Cuenta y credenciales** se muestran enmascaradas (igual que en
  el PC), con **Reemplazar** (las nuevas se aplican en el próximo inicio de
  sesión) y **Eliminar** (borra las claves, cierra la sesión con
  `logOutAndShutdown`, borra `files/telegram` y vuelve al formulario de claves).
  En la pantalla de login también hay «Usar otras credenciales» por si hay
  claves guardadas pero la sesión no está iniciada.
- **Sesión** cifrada con Android Keystore.
- **Reproducción actual**: el archivo se descarga a caché (uniendo partes si es
  dividido) y se abre con componentes del sistema: `VideoView` para video,
  `MediaPlayer` para audio, `BitmapFactory` con zoom para imagen y vista de
  texto para documentos de texto. PDF y otros se abren con un intent +
  `FileProvider` conservando el nombre real. **Pendiente**: libVLC
  (`org.videolan.libvlc`) para MKV/AC3/HEVC y reproducción sin descargar todo.
- **Archivos divididos**: la descarga une las partes en su offset global; la
  subida corta en 1.5 GiB con el mismo umbral (~1.95 GB) que el PC. **Pendiente**:
  servidor HTTP local con `Range` (como `mediaServer.ts`) para seek/streaming
  directo en archivos de varios GB.
- **Segundo plano (pendiente)**: `WorkManager` para la cola de subida y un
  `ForegroundService` mientras haya transferencia activa (Android duerme las
  apps y corta las subidas largas). Hoy las transferencias viven mientras la app
  está abierta.

### 3.1 Compilar TDLib en Windows

No hay artefacto oficial de TDLib para Android (el AAR de Maven es de 2022 y no
se usa). Se compila desde el código fuente con `scripts/build-tdlib.ps1`, en dos
pasos:

1. **Herramientas de host**: TDLib genera parte de su código con programas que
   corren en el PC (`tl-parser`, `generate_json`, `gperf`). Hacen falta un
   compilador de Windows (llvm-mingw) y `gperf` de MSYS2. El script aplica un
   parche local a `TdSetUpCompiler.cmake` porque lld no acepta
   `--exclude-libs`. Añade al `PATH` los `.dll` de gperf y de llvm-mingw.
2. **Por ABI**: CMake + NDK r27c, OpenSSL de `android_openssl` (KDAB) y el
   puente `app/src/main/cpp/tdjson_jni.cpp`. Los `.so` quedan en
   `app/src/main/jniLibs/<abi>/` y **no se versionan** (~34 MB de TDLib por
   ABI). Ojo: `libtdjson.so` sale en la **raíz** de `build-<abi>/`, no en
   `tdjson/`. El puente JNI se enlaza con `-static-libstdc++`.

Detalle de las versiones y comandos exactos: [`android/README.md`](../android/README.md).

## 4. Contrato de datos

El índice que ya sube el PC a Mensajes guardados:

```json
{
  "_aviso": "NO BORRAR ESTE ARCHIVO…",
  "version": 1,
  "revision": 1302,
  "generatedAt": "2026-12-25T00:00:00.000Z",
  "nodes": [ { "id": "…", "name": "…", "kind": "file", "parentId": "…", "size": 0, "storage": { "parts": [] }, "createdAt": 0, "updatedAt": 0, "starred": false, "trashed": false } ],
  "settings": { "theme": "light", "view": "grid", "accent": "blue" },
  "backup": { "…": "configuración del respaldo automático" }
}
```

Reglas para no perder datos:

1. **Un solo índice**: el caption es exactamente
   `TGPlusDrive Index v1 — NO BORRAR / DO NOT DELETE` (guion largo `—`). Al
   sincronizar, ambos lados listan **todos** los mensajes de índice, leen el más
   reciente, hacen pull-before-push y, tras subir, borran todos los anteriores.
   Antes Android usaba `-` y el PC `—`, así que Telegram mostraba dos índices
   con el mismo nombre que no se reconciliaban.
2. **Pull antes de push**: al abrir, al volver a la app (auto-sync cada 30 s) y
   al sincronizar se descarga el índice y se compara `revision`. Si el remoto es
   mayor y no hay cambios locales, se adopta (el PC conserva solo los `caption`
   locales). Si ambos lados tienen cambios, se fusiona por `id` quedándose con
   el `updatedAt` más reciente (en empate gana el local) y se sube una revisión
   por delante de ambos.
3. **La revisión solo cuenta cambios reales**: cada operación de la unidad sube
   `revision + 1`; leer o apuntar al mensaje del índice **no** incrementa la
   revisión. El PC persiste la revisión sincronizada en `index.revision`; si no
   existe (datos antiguos) y el puntero local no coincide con el índice remoto
   más reciente, se considera que hay cambios locales pendientes y se fusiona.
4. **Fusión fina pendiente (lápidas)**: la papelera (`trashed`) se propaga por
   `updatedAt`, pero un borrado definitivo en un lado aún puede resucitar el
   nodo si el otro conserva su copia y fusiona. Sigue pendiente un registro de
   lápidas por nodo.
5. **Nunca** deducir la organización solo de los captions: el caption identifica
   el archivo, el índice manda en nombres y carpetas.

Miniaturas y auto-sync (Android):

- `ThumbnailLoader` pide el mensaje a TDLib y usa la miniatura que ya generó
  Telegram (`document.thumbnail`, `video.thumbnail`, tamaño pequeño de
  `photo.sizes` o `minithumbnail`), la guarda en `cache/thumbs` y la decodifica
  con muestreo (máx. 320 px). `NodeCard` la muestra recortada y, si no hay,
  vuelve al `NodeIcon` (igual que el PC cuando Telegram no tiene miniatura).
- `GdRoot` sincroniza en silencio al pasar a `RESUMED` y cada 30 s mientras la
  app está visible (con límite de 5 s entre intentos), para que las carpetas o
  cambios hechos en el PC aparezcan sin pulsar nada.
- El archivo del índice subido se conserva en `cache/index/`: TDLib usa esa ruta
  como copia local del mensaje. Si falta (caché borrada), `TdIndexReader` llama a
  `deleteFile` y lo vuelve a descargar.

## 5. Fases

| Fase | Contenido | Estado |
|---|---|---|
| 0 · Vista previa | UI con tokens e iconos compartidos, datos de ejemplo | Hecha (sin datos de ejemplo) |
| 1 · Motor | TDLib, login QR/código, índice real, navegar y buscar | **Hecha** |
| 2 · Archivos | Subir (normal/dividido), descargar, reproducir, progreso, cancelar | **Parcial**: falta streaming Range/libVLC y segundo plano |
| 3 · Respaldo | Fotos y videos de la cámara, segundo plano, reanudación | Pendiente (el respaldo del PC se muestra y protege) |
| 4 · Multidispositivo | Escritura del índice con revisión y sincronización PC ↔ Android | **Casi**: sync real, auto-sync, índice único y fusión por `updatedAt`; faltan lápidas de borrado definitivo |
| 5 · Publicación | Firma, APK en GitHub, ficha de Play Store | Pendiente |

## 6. Riesgos conocidos

- **Códecs**: no todo MKV/AC3 se reproduce con ExoPlayer; de ahí libVLC.
- **Batería**: fabricantes agresivos (Xiaomi, Samsung, Huawei) matan servicios;
  hay que pedir exclusión de optimización y probarlo en equipos reales.
- **Play Store**: publicar un cliente de Telegram tiene requisitos de marca y de
  uso de la API; el APK directo en GitHub siempre es posible.
- **Tamaño**: libVLC suma 60–80 MB; usar *ABI splits* (arm64 principal).
- **Índice**: es un archivo único; dos escritores simultáneos se pisan. Se
  mitiga con pull-before-push, fusión por `updatedAt` y un solo mensaje de índice
  (se borran los duplicados). Los borrados definitivos aún no tienen lápidas. Ver §4.

## 7. Decisiones pendientes del autor

1. ~~`api_id`/`api_hash` de Android en my.telegram.org.~~ Se usan las mismas
   del PC (identifican a la app, no al dispositivo).
2. Android mínimo: propuesta **8.0 (API 26)**.
3. Distribución: **APK en GitHub** primero y Play Store después.
4. Nombre del paquete definitivo: hoy `com.tgplusdrive.app` (igual que el appId
   del PC).
