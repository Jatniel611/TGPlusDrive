# TGPlusDrive 1.2.0 — Windows + Android

Versión centrada en la **velocidad de sincronización entre PC y Android**, en
**miniaturas más ágiles en el teléfono** y en una **caché local transparente**
en Android. El contrato de datos (índice único, lápidas, captions, subidas
divididas, respaldo y credenciales) no cambia.

## Sincronización PC ↔ Android casi instantánea

- **PC**: escucha los mensajes nuevos de Mensajes guardados con `NewMessage` de
  GramJS (filtro de documento de índice y `PeerUser` propio). Cuando el
  teléfono publica un índice, el PC lo trae con un debounce de ~600 ms en vez
  de esperar a recuperar el foco. El push tras un cambio local baja de 4 s a
  ~0,9 s. Queda un polling de respaldo cada 30 s solo con la ventana enfocada.
- **Android**: escucha `updateNewMessage`/`updateNewChannelMessage` de TDLib en
  el chat de Mensajes guardados y lanza una sincronización forzada ~400 ms
  después de un índice ajeno (con cola si ya hay una en curso). El debounce de
  subida baja de 3 s a 1 s; el bucle de 30 s se mantiene como respaldo.
- **Menos descargas de índice**: ambos lados comparan el id del último mensaje
  remoto con el índice ya conocido y, si coincide, no descargan el JSON otra
  vez. En el PC, `isDirtySinceIndex()` detecta cambios locales aunque la unidad
  quede vacía (por ejemplo, al borrar todos los nodos).
- **Operaciones serializadas**: `runIndexOp` en el PC evita que un pull y un
  push simultáneos se pisen. Los watchers se limpian al cambiar de perfil,
  cerrar sesión, eliminar credenciales o salir.
- **Menos peticiones**: en Android se cachean `getMe` y el chat de Mensajes
  guardados (antes se pedía `getMe` en cada miniatura y sincronización) y la
  descarga del índice y de miniaturas es síncrona, sin sondeo cada 250–300 ms.

## Miniaturas más ágiles en Android

- Carga perezosa: solo se piden las miniaturas de las tarjetas visibles, igual
  que en el PC.
- Caché en memoria (LRU de 96 imágenes decodificadas): al hacer scroll las
  tarjetas reaparecen al instante sin volver a decodificar el archivo.
- Semáforos separados: la descarga/copia de miniaturas (4 en paralelo) ya no se
  bloquea con la extracción pesada de fotogramas de video (1 a la vez, solo
  para MKV u otros videos sin miniatura de Telegram).
- Un fallo transitorio ya no marca la miniatura como fallida para siempre:
  se reintenta tras un cooldown de 60 s.
- Tras copiar la miniatura (o la imagen pequeña de respaldo) a la caché propia
  se libera el archivo de TDLib con `deleteFile`, sin dejar copias dobles.

## Caché local en Android

- Se desactiva la **auto-descarga** de TDLib en todas las redes: la app pide
  solo lo que necesita (miniaturas visibles, índice y ventanas de streaming).
- **Ajustes → Caché local** ahora mide y libera las cuatro carpetas que pueden
  crecer: archivos de TDLib (`telegram/files`), miniaturas (`thumbs`), copias
  del visor (`files`) y archivos unidos (`open`). Se conserva `cache/index`
  porque TDLib guarda ahí la ruta del último índice subido.
- ¿Por qué el PC ocupa poco y Android varios GB? En Windows los archivos se
  transmiten bajo demanda (streaming con `Range`) y solo se guardan miniaturas
  y vistas previas propias, podadas a los 30 días. En Android TDLib acumulaba
  descargas automáticas, miniaturas y parciales de streaming; con esta versión
  se evita la auto-descarga y todo queda medido y liberable desde Ajustes.

## Windows 1.2.0

- Misma versión que Android para el buscador de actualizaciones.
- Incluye la sincronización más rápida y fiable descrita arriba. El resto de
  funciones se mantiene: mpv en ventana propia, subida dividida, SHA-256,
  duplicados, respaldo automático, restauración de carpetas, búsqueda
  tolerante, multiperfil y actualizaciones.

## Descargas

En la página del release:

- `TGPlusDrive Setup 1.2.0.exe` (**instalador recomendado para Windows**)
- `TGPlusDrive 1.2.0.exe` (portable para Windows)
- `TGPlusDrive-android-1.2.0-universal.apk` (**cualquier teléfono**)
- `TGPlusDrive-android-1.2.0-arm64-v8a.apk` (teléfonos de 64 bits)
- `TGPlusDrive-android-1.2.0-armeabi-v7a.apk` (teléfonos ARM de 32 bits)
- `TGPlusDrive-android-1.2.0-x86_64.apk` (emuladores x86_64)
- `SHA256SUMS.txt`

> Los APK están firmados con la misma clave de publicación que la 1.1.x, así que
> se instalan encima sin perder la sesión. Los ejecutables de Windows siguen sin
> firma de código: SmartScreen puede avisar.
