# TGPlusDrive 1.2.1 — Windows + Android

Versión de mantenimiento centrada en la **caché local de Android**: ahora las
miniaturas ocupan poco y la caché tiene un límite, en vez de crecer varios GB
al explorar carpetas. El contrato de datos y el resto de funciones no cambian.

## Android 1.2.1

- **Miniaturas pequeñas y normalizadas**:
  - Todas las miniaturas se guardan como **JPEG de máx. 512 px (calidad 82)**,
    igual que en el PC.
  - Las imágenes sin miniatura de Telegram descargan el original solo como
    último recurso, pero ya **no se guarda el original**: se redimensiona y se
    guarda únicamente la miniatura resultante.
- **Caché con límite y limpieza automática**:
  - `cache/thumbs` tiene un **límite de 64 MB**; al superarlo se recortan las
    miniaturas menos usadas (LRU) hasta 48 MB.
  - Se eliminan automáticamente las miniaturas de más de **30 días**.
  - Al arrancar se borran los formatos antiguos (`v2 .img`), que podían incluir
    imágenes completas de varios MB, por lo que la caché vieja de varios GB se
    reduce sola.
  - Los temporales de TDLib (`telegram/files`) se borran tras usar cada
    miniatura o stream y se podan restos antiguos al iniciar (más de 1 h o si
    superan 64 MB).
- **Ajustes → Caché local**: sigue midiendo las cuatro carpetas y **Liberar**
  las limpia todas sin tocar los archivos de Telegram ni el índice.

## Windows 1.2.1

- Misma versión que Android para el buscador de actualizaciones.
- Sin cambios funcionales respecto a la 1.2.0.

## Descargas

En la página del release:

- `TGPlusDrive Setup 1.2.1.exe` (**instalador recomendado para Windows**)
- `TGPlusDrive 1.2.1.exe` (portable para Windows)
- `TGPlusDrive-android-1.2.1-universal.apk` (**cualquier teléfono**)
- `TGPlusDrive-android-1.2.1-arm64-v8a.apk` (teléfonos de 64 bits)
- `TGPlusDrive-android-1.2.1-armeabi-v7a.apk` (teléfonos ARM de 32 bits)
- `TGPlusDrive-android-1.2.1-x86_64.apk` (emuladores x86_64)
- `SHA256SUMS.txt`

> Los APK están firmados con la misma clave de publicación que la 1.1.x/1.2.0,
> así que se instalan encima sin perder la sesión. Los ejecutables de Windows
> siguen sin firma de código: SmartScreen puede avisar.
