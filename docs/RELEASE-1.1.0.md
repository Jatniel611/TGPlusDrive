# TGPlusDrive 1.1.0 — Windows + Android

Primera versión estable conjunta: **TGPlusDrive para Windows 1.1.0** y la
**app nativa para Android 1.1.0**, compartiendo el mismo índice y la misma
organización en Mensajes guardados.

## App Android estable (nueva)

- App **nativa para teléfonos** hecha en Kotlin + Jetpack Compose, sin WebView,
  con la misma apariencia, iconos, temas y diez paletas de color que el PC.
- **Telegram con TDLib oficial**: inicio de sesión con teléfono + código, 2FA o
  QR; credenciales `api_id`/`api_hash` cifradas con Android Keystore y
  gestionables desde Ajustes (enmascaradas, reemplazar o eliminar).
- **Sincronización bidireccional real con el PC**: un solo índice en Mensajes
  guardados, pull-before-push, fusión por `updatedAt`, lápidas de borrado
  definitivo y auto-sincronización al volver a la app y cada 30 s.
- **Archivos y carpetas**: navegar, buscar sin distinguir tildes, crear, mover,
  renombrar, destacar, papelera, restaurar y borrar definitivamente. Insignias
  de tipo de archivo en las miniaturas con los mismos colores que el PC.
- **Subidas**: archivos normales y **divididos** con el mismo contrato que el PC
  (umbral ~1.95 GB / ~3.95 GB, partes de 1.5 GiB). Las subidas grandes no se
  copian enteras a la caché y siguen en segundo plano con WorkManager, incluso
  tras cerrar o matar la app.
- **Descargas directas a SAF**: se elige la carpeta de destino y el archivo se
  escribe por ventanas de 8 MiB directamente en ella; no se necesita una copia
  completa en la caché. Cancelar o fallar deja el destino intacto y limpia los
  temporales.
- **Reproductor con streaming**: video y audio con libVLC contra un servidor
  local con soporte `Range`, sin descargar todo el archivo. Incluye selector de
  pistas de audio y subtítulos, pantalla completa y limpieza de caché al cerrar.
- **Miniaturas reales** de imágenes, videos y PDF, con extracción de fotograma
  (MediaCodec y respaldo libVLC) para videos sin miniatura de Telegram.
- **Respaldo automático del teléfono** con SAF a una carpeta propia en
  Telegram: sube nuevos/modificados, detecta renombres por hash, admite archivos
  divididos sin copia completa, pausa/reanudación y protección de la raíz activa.
- **APK firmado**: `arm64-v8a` para teléfonos reales y `x86_64` para emuladores.
  Requiere Android 8.0 (API 26) o superior.

## Windows 1.1.0

- **Lápidas de borrado definitivo**: un archivo borrado definitivamente en
  Windows o Android ya no reaparece al sincronizar con el otro dispositivo.
- **Respaldo PC/teléfono con dueño independiente**: la configuración del
  respaldo viaja en el índice; solo las carpetas de respaldo **activas** están
  protegidas y cada dispositivo conserva su propia raíz.
- Compatibilidad completa con el nuevo índice de Android: un solo mensaje de
  índice, revisión compartida y reconciliación automática al enfocar la ventana.
- El resto de funciones del PC se mantienen: mpv en ventana propia, subida
  dividida, SHA-256, duplicados, respaldo automático, restauración de carpetas,
  búsqueda tolerante, multiperfil y actualizaciones.

## Descargas

En la página del release:

- `TGPlusDrive Setup 1.1.0.exe` (**instalador recomendado para Windows**)
- `TGPlusDrive 1.1.0.exe` (portable para Windows)
- `TGPlusDrive-android-1.1.0-arm64-v8a.apk` (teléfonos Android)
- `TGPlusDrive-android-1.1.0-x86_64.apk` (emuladores x86_64)
- `SHA256SUMS.txt`

## Notas

- Tus datos, carpetas, favoritos y respaldos se conservan al actualizar.
- El ejecutable de Windows sigue **sin firma de código**: SmartScreen puede
  avisar la primera vez. Verifica el SHA-256 publicado en el release.
- El APK de Android está firmado con una clave de publicación propia. Para
  futuras actualizaciones directas hay que conservar esa clave.
- Limitaciones conocidas de Android: el layout de tablet/horizontal y la ficha
  de Play Store quedan para próximas versiones; algunos fabricantes pueden
  restringir el trabajo en segundo plano (WorkManager) y conviene permitir la
  ejecución en segundo plano si se usa el respaldo automático.
