# TGPlusDrive para Android

App **nativa para teléfonos** con la **misma apariencia que el PC**. No es un
port: Electron no corre en Android y `mpv.exe` tampoco, así que se comparte el
**contrato de datos** y el **sistema de diseño**, no el código de la interfaz.

Estado: **versión estable 1.3.0 publicada** (fases 1–4 implementadas: motor
TDLib, streaming, segundo plano y respaldo por SAF; carpeta `android/`). La app
pide las claves `api_id`/`api_hash` una vez (cifradas con Android Keystore),
conecta con Telegram (teléfono+código, 2FA o QR), lee el índice real de Mensajes
guardados (`tgplusdrive-index.json`) y lo **escribe** cuando cambias algo. Ya no
hay datos de ejemplo. APKs firmados en el release de GitHub:
`arm64-v8a`, `armeabi-v7a` (teléfonos de 32 bits), `x86_64` (emuladores) y
universal. Requiere Android 6.0+ (API 23) e incluye **Buscar actualizaciones**
(barra superior y Ajustes → Acerca de), que consulta GitHub Releases y elige el
APK de la ABI del dispositivo.

Verificado el 25–26/12/2026 en un emulador **Pixel 10 Pro** (Android 16,
1280×2856): APK de depuración, login hasta el formulario de teléfono y QR real,
carga del índice real (carpetas primero y la de respaldo anclada), botón de
sincronizar índice en la barra superior, Configuración completa (credenciales
enmascaradas, tema, paletas, sincronizar, caché local, cuenta y donación), tema
claro y oscuro, las diez paletas (recordadas en `SharedPreferences`), buscador,
navegación por carpetas, botón Atrás, barra de selección opaca, crear carpeta,
renombrar, mover, destacar, papelera/restaurar/borrar definitivamente, subir
archivo, descargar, cancelar transferencias, vista previa de imagen/texto,
video y audio con **streaming por rangos/libVLC**, **subidas en segundo plano**
que sobreviven a `force-stop`, **respaldo automático de una carpeta del teléfono
con SAF**, **lápidas** que impiden resucitar borrados definitivos y
**sincronización bidireccional con el PC** (los cambios del teléfono los adopta
el PC y viceversa). Capturas en `docs/screenshots/android-*.png`.

**Visor/editor de PDF interno (1.3.0)**: sin WebView, offline y gratuito. Usa
`PdfRenderer` del sistema para dibujar y PdfBox-Android para editar; incluye
zoom/pan, búsqueda, rotación de vista, resaltar/subrayar/tachar/lápiz/texto/
notas/firma, formularios AcroForm, organizador de páginas (girar, reordenar,
borrar, extraer y combinar PDF) y **contraseñas**: abre PDFs protegidos pidiendo
la contraseña (la copia de trabajo se descifra en caché; el original no se toca)
y permite guardar copias o reemplazos con contraseña de apertura AES-256, o
quitarla desactivando el interruptor al guardar.

**Pendiente para paridad total**: layout de tablet/horizontal, ficha de Play
Store y pulido de casos límite (subidas muy largas con restricciones del
fabricante). La publicación del APK firmado en GitHub ya está hecha (1.1.0); la
fusión usa lápidas por nodo y resuelve conflictos de `updatedAt`.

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

## 3. Arquitectura

```
  android/
    app/src/main/java/com/tgplusdrive/app/
    ui/                 Compose: pantallas, componentes, tema generado
    data/               modelo, índice local (JSON), repositorio
    telegram/           TDLib: login, Mensajes guardados, subida por partes,
                        MediaStreamServer (Range) y AndroidBackup (SAF)
    work/               WorkManager: cola de subida y respaldo periódico
    DriveRuntime.kt     estado compartido entre la UI y los workers
```

- **TDLib** (oficial) para MTProto: login por QR y código, 2FA, subida por
  partes, búsqueda en Mensajes guardados y descarga por `downloadFile`/`getFile`.
  Se enlaza por la interfaz `tdjson` (JNI propio, sin SWIG): el mismo JSON que
  ya usa el PC con GramJS.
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
- **Reproducción**: video y audio usan **libVLC** (`libvlc-all:3.6.2`) contra
  un servidor HTTP local (`MediaStreamServer`, `127.0.0.1` con puerto efímero y
  token aleatorio) que responde `HEAD`/`Range` con `206`/`416`. El servidor pide
  a TDLib solo una ventana parcial de 8 MiB por archivo, coordina la ventana
  única de streaming de TDLib (espera si el seek cae dentro, cambia con histéresis
  si salta lejos) y lee el archivo parcial en sus offsets reales, así que
  también funciona con archivos divididos. Al cerrar el visor libera sockets,
  cancela descargas y **borra la caché local del nodo** (`cache/files/<id>`,
  `cache/open/<id>` y los archivos de TDLib con `deleteFile`) para que los
  videos/audios vistos no acumulen GB; una guarda (`setActiveViewer`) evita que
  el borrado tras una descarga elimine la caché de un visor todavía abierto.
  - **Controles del reproductor**: menú de **pistas de audio** y de
    **subtítulos** (con «Desactivados») usando `audioTracks`/`spuTracks` y los
    eventos `ESAdded`/`ESDeleted`/`ESSelected`; se filtran las entradas `-1`
    («Disable») que añade libVLC y se conservan las listas conocidas cuando
    libVLC las descarga al llegar a `EndReached` (el botón Audio no desaparece).
    **Pantalla completa** con `WindowInsetsControllerCompat`, orientación
    horizontal, `FLAG_KEEP_SCREEN_ON` y `Back` que sale primero de pantalla
    completa; al cerrar se restauran barras y orientación.
  - **Rutas locales obsoletas de TDLib**: tras subir, TDLib conserva como ruta
    local la copia temporal de `pending_uploads` (ya borrada) con
    `is_downloading_completed=true`; `ensureAvailable`/`downloadMessageFile`
    detectan que la ruta no existe, llaman a `deleteFile` y vuelven a pedir la
    ventana/descarga. Al confirmar una subida se hace `deleteFile` del `fileId`
    para que TDLib olvide esa ruta.
  Imagen (zoom), texto y PDF/otros siguen descargando a caché o abriendo con
  intent + `FileProvider` conservando el nombre real.
- **Descargas directas con carpeta de destino (SAF)**: tocar un archivo no
  previsualizable (zip/rar/exe/apk/bin…) o pulsar **Descargar** (selección, menú
  contextual o visor) abre primero el selector de carpeta `OpenDocumentTree`; al
  elegirla se guarda con `saveToFolder(ids, treeUri)` vía `DocumentsContract`,
  recreando la estructura de carpetas relativa a la raíz elegida y
  sobrescribiendo archivos del mismo nombre. Se toma permiso persistente de
  lectura/escritura. El archivo se escribe **directo al destino**: primero en un
  documento temporal `<nombre>.tgpd-tmp` y solo al completar y verificar el
  tamaño se renombra al nombre final (si el proveedor no permite renombrar, se
  copia y se borra el temporal). No se arma una copia completa en
  `cache/files/<id>`: se piden ventanas parciales de TDLib de **8 MiB**
  (`downloadFile` con `offset`/`limit` y `getFile` para `download_offset` /
  `downloaded_prefix_size`) y se lee el archivo parcial por offsets absolutos;
  al copiar cada ventana se cancelan y borran los archivos de TDLib
  (`cancelDownloadFile` + `deleteFile`), por lo que la caché se mantiene en
  unos pocos MiB aunque el archivo dividido mida GB. El progreso y el estado
  «Listo» solo avanzan con bytes ya escritos en el destino y el renombrado
  terminado; cancelar o fallar borra el temporal SAF, `cache/files/<id>`, la
  caché de TDLib y deja el archivo previo del destino intacto. La tarea se lanza
  desligada de la UI (`startSaveToFolder` sobre el scope de `TdDrive`) y corre
  en `Dispatchers.IO`. `saveToDownloads` usa el mismo streaming hacia MediaStore
  como respaldo interno. Verificado en el emulador con un archivo dividido de
  10 MiB (hash SHA-256 idéntico, sin restos en caché), con un MKV de 2.9 GiB
  (descarga completa y cancelación a mitad sin dejar temporales) y con
  sobrescritura del archivo existente.
- **Insignias de extensión (como el PC)**: las tarjetas de archivo muestran
  `ExtensionBadge` en la esquina inferior derecha de la miniatura con las mismas
  reglas y colores que `ExtensionBadge` del PC (`video` rosa, `audio` violeta,
  `image` esmeralda, `archive` ámbar, `doc` azul, `code` cian; extensión
  desconocida en azul, texto de 8 sp en mayúsculas, borde redondeado de 4 dp).
  `badgeExtOf` acepta 1–6 letras/números; `DriveStore.categoryOf` replica
  `FileIcon.tsx` (mime `video/|audio/|image/` primero y después las mismas
  listas de extensiones ampliadas). Verificado visualmente con MP4/MKV, RAR/GZ,
  WEBP, M4A/MP3, BIN y JSON.
- **Archivos divididos**: la subida corta en 1.5 GiB con el mismo umbral
  (~1.95 GB) que el PC; descargas y streaming unen las partes por su offset
  global (el proxy `Range` lo hace sin bajar el archivo completo).
  - **Sin copia completa en `filesDir`**: si el archivo supera el umbral de
    división (elegido por selector SAF o por el respaldo del teléfono), no se
    copia entero: se guarda el URI con permiso persistente y cada parte se
    extrae a un temporal de su tamaño dentro de `pending_uploads/<id>/`, se sube
    y se borra antes de preparar la siguiente (pico de espacio = una parte).
    El SHA-256 se calcula en streaming mientras se leen las partes en orden.
    Los archivos que no se dividen sí se copian a `filesDir`, pero antes se
    comprueba el espacio libre con margen (32 MiB) y se avisa con un error claro.
  - Verificado en el emulador con un MKV de 3.1 GB y 1.9 GB libres: se crea
    solo la parte 1 (1.5 GiB), la subida arranca sin `ENOSPC` y al cancelar se
    limpian cola, temporales, permiso URI y mensaje temporal (el espacio vuelve
    al valor inicial). También con umbrales de prueba bajos (100 MB → 2 partes)
    se verificó `sha256` y la unión de partes en PC.
- **Segundo plano**: `WorkManager` con trabajo único `gd-background-work`
  (`CoroutineWorker` en primer plano con notificación `dataSync` en el canal
  `gd-background`). La cola de subida persiste `filesDir/upload_queue.json`
  (padre, ruta/URI, tamaño, SHA-256, nodo, `inFlight` y partes ya subidas). Los
  archivos pequeños viven en `filesDir/pending_uploads/<transferId>/`; los
  grandes divididos solo tienen ahí el trozo temporal de la parte en curso.
  Al volver a abrir la app la cola se reanuda directamente al quedar lista la
  sesión (además de programar el worker; `schedule()` usa `REPLACE` para no
  dejar cadenas de trabajos atascadas tras un `force-stop`). Si el proceso murió
  con `inFlight=true`, antes de reintentar se borran los mensajes huérfanos con
  el mismo `nodeId` (TDLib puede reanudar el envío pendiente del proceso
  anterior) y los temporales viejos. Verificado con un archivo dividido:
  `force-stop` a mitad de la parte 1 + relanzar → quedan exactamente 2 partes,
  SHA-256 correcto, cola y temporales vacíos y sin mensajes duplicados.
  El respaldo del teléfono tiene además un trabajo periódico de 15 min
  (`gd-periodic-backup`).
- **Respaldo del teléfono (carpeta SAF)**: `AndroidBackupManager` elige una
  carpeta con el selector SAF y la espeja a una carpeta raíz de la VFS marcada
  `backup: true` + `backupOwner: "android"`. Manifiesto local en
  `filesDir/android_backup.json` (carpetas, entradas por ruta relativa con
  tamaño/mtime/SHA-256/nodo, `skipped`, `metaUpdatedAt`); configuración viaja en
  `db.androidBackup` del índice (`enabled`, `treeUri`, `folderName`,
  `rootFolderId`, `token`, `skipped`, `updatedAt`). Sube nuevos/modificados,
  detecta renombres por hash, **no borra en Telegram** lo que borres en el
  teléfono, pide dos confirmaciones para borrar archivos del respaldo y los
  apunta en `skipped` (con opción de reincluirlos). Los archivos que se dividen
  no se copian enteros: se calcula el hash leyendo el SAF en streaming y se
  suben por partes desde su URI (`uploadBackupUri`), con el mismo pico de una
  parte. Escaneo al volver a la app (con límite de 60 s) y por el worker
  periódico.
- **Protección de respaldos (solo raíces activas)**: tanto el PC como Android
  protegen únicamente la raíz cuyo respaldo está **activo**; si se desactiva, la
  carpeta conserva `backup: true` y se muestra gris «Desconectado», pero se
  puede renombrar, mover, mandar a papelera o borrar como una carpeta normal.
  Los dueños (`backupOwner: "pc" | "android"`) son independientes: el PC y el
  teléfono pueden tener cada uno su propia raíz sin pisarse. Si dos dispositivos
  cambian el metadato a la vez gana el `updatedAt` más reciente y los `skipped`
  se unen.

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
  "tombstones": { "<id-borrado-definitivamente>": 1798301690961 },
  "settings": { "theme": "light", "view": "grid", "accent": "blue" },
  "backup": { "…": "configuración del respaldo automático del PC" },
  "androidBackup": { "enabled": false, "treeUri": "content://…", "folderName": "…", "rootFolderId": "…", "token": "…", "skipped": {}, "updatedAt": 1798301328938 }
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
4. **Lápidas para borrados definitivos**: al borrar definitivamente se guarda
   `tombstones[id] = epochMs` en el índice. La fusión hace la **unión** de
   lápidas quedándose con el timestamp máximo, descarta todo nodo con
   `tombstone >= updatedAt` y poda las lápidas con más de **90 días** en ambos
   lados. La papelera (`trashed`) sigue propagándose por `updatedAt`. Verificado
   en ambos sentidos PC→Android y Android→PC sin resurrección.
5. **Nunca** deducir la organización solo de los captions: el caption identifica
   el archivo, el índice manda en nombres y carpetas.

Miniaturas y auto-sync (Android):

- `ThumbnailLoader` pide el mensaje a TDLib y usa la miniatura que ya generó
  Telegram (`document.thumbnail`, `video.thumbnail`, tamaño pequeño de
  `photo.sizes` o `minithumbnail`), la guarda en `cache/thumbs` y la decodifica
  con muestreo (máx. 320 px). `NodeCard` la muestra recortada y, si no hay,
  vuelve al `NodeIcon` (igual que el PC cuando Telegram no tiene miniatura).
- **Miniaturas de video sin thumbnail de Telegram** (típico en MKV): se extrae
  un fotograma por streaming con `VideoFrameExtractor` (`MediaExtractor` +
  `MediaCodec` con salida YUV en memoria sobre un `MediaDataSource` con `Range`),
  probando 10 s, 30 s, 60 s, 20 % de la duración y 0, y descartando fotogramas
  casi negros (umbral de luma 12). **No** se usa `MediaMetadataRetriever` por
  HTTP: Stagefright lee secuencialmente e ignora los seeks en archivos grandes o
  divididos, y devuelve fotogramas negros (en local sí funciona). La caché usa
  el sufijo `_v2.img` para invalidar miniaturas negras de versiones anteriores.
- **Respaldo con libVLC** (`VlcFrameExtractor`): si ningún `MediaCodec` del
  dispositivo puede decodificar el video (p. ej. HEVC Main 10 en un equipo sin
  decodificador de 10 bits), libVLC lo decodifica por software y se captura el
  fotograma en un `SurfaceTexture` + EGL pbuffer sin mostrar ventana. Solo se
  ejecuta una extracción VLC a la vez (semáforo); los decodificadores de
  `MediaCodec` se prueban primero por hardware y luego los de software.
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
| 2 · Archivos | Subir (normal/dividido), descargar, reproducir, progreso, cancelar | **Hecha**: streaming Range/libVLC y subidas en segundo plano con WorkManager |
| 3 · Respaldo | Carpeta del teléfono con SAF, segundo plano, reanudación | **Hecha (carpeta elegida)**: respaldo del PC y del teléfono, protección por dueño y `skipped` |
| 4 · Multidispositivo | Escritura del índice con revisión y sincronización PC ↔ Android | **Hecha**: sync real, auto-sync, índice único, fusión por `updatedAt` y lápidas |
| 5 · Publicación | Firma, APK en GitHub, ficha de Play Store | **APK firmado publicado** (`armeabi-v7a`, `arm64-v8a`, `x86_64` + universal); Play Store pendiente |

## 6. Riesgos conocidos

- **Códecs**: no todo MKV/AC3 se reproduce con ExoPlayer; de ahí libVLC.
- **Batería**: fabricantes agresivos (Xiaomi, Samsung, Huawei) matan servicios;
  hay que pedir exclusión de optimización y probarlo en equipos reales.
- **Play Store**: publicar un cliente de Telegram tiene requisitos de marca y de
  uso de la API; el APK directo en GitHub siempre es posible.
- **Tamaño**: libVLC suma 60–80 MB; usar *ABI splits* (arm64 principal).
- **Índice**: es un archivo único; dos escritores simultáneos se pisan. Se
  mitiga con pull-before-push, fusión por `updatedAt`, lápidas y un solo mensaje
  de índice (se borran los duplicados). Las lápidas se podan a los 90 días: un
  dispositivo que lleve más tiempo sin sincronizar y conserve una copia de un
  nodo borrado podría resucitarlo al fusionar; conviene abrir la app al menos una
  vez cada 90 días. Ver §4.

## 7. Decisiones pendientes del autor

1. ~~`api_id`/`api_hash` de Android en my.telegram.org.~~ Se usan las mismas
   del PC (identifican a la app, no al dispositivo).
2. Android mínimo: **6.0 (API 23)** desde la 1.1.1, con TDLib compilado para API 23.
3. Distribución: **APK en GitHub** publicado en 1.1.0; Play Store pendiente.
4. Nombre del paquete definitivo: hoy `com.tgplusdrive.app` (igual que el appId
   del PC).
