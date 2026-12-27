# TGPlusDrive 1.2.2 — Windows + Android

Versión centrada en eliminar los **picos de caché en Android al navegar por
carpetas con muchos videos**, aunque no se abra ningún archivo. El contrato de
datos y el resto de funciones no cambian.

## Android 1.2.2

- **La caché local muestra el tamaño real en disco**: antes sumaba
  `File.length()`, que en los archivos parciales dispersos (sparse) de TDLib
  devuelve el tamaño lógico del video completo (varios GB). Ahora se usan los
  bloques asignados (`st_blocks`), tanto en **Ajustes → Caché local** como en
  las podas automáticas.
- **Miniaturas de video acotadas**:
  - Al navegar por una carpeta, solo se descarga la miniatura de Telegram si
    existe. Si el video no tiene miniatura (MKV o documentos de video) y hay que
    extraer un fotograma por streaming, el stream temporal tiene un **tope de
    24 MiB** por miniatura.
  - Las descargas parciales de TDLib se cancelan y se borran de forma fiable al
    liberar el stream: el servidor ya no puede volver a pedir una ventana
    después de cancelar y borra también la ruta física conocida.
- **Limpieza al cerrar el visor en todas las categorías**: imágenes, texto, PDF,
  video y audio liberan el original descargado a TDLib. En PDF se conserva
  únicamente la copia de `cache/open` que otra app pueda estar leyendo.
- **Mantenimiento periódico cada 60 s** (sin interrumpir un visor o stream
  activo): poda `cache/thumbs`, restos de TDLib (`telegram/files`) y copias de
  `cache/open`.
- **Cachés más ligeras**:
  - Miniaturas `v4`: JPEG de máx. **384 px (calidad 78)**; `cache/thumbs` con
    tope duro de **48 MB** (recorta a 32 MB) y poda a los 30 días. Al arrancar
    se eliminan las miniaturas `v3` anteriores.
  - `cache/open` con tope de **64 MB** (recorta a 32 MB) y poda por antigüedad.
  - El respaldo de imágenes sin miniatura solo descarga originales de **≤4 MB**
    y de uno en uno; nunca guarda el original.
- **Ajustes → Caché local** sigue midiendo las cuatro carpetas; **Liberar** las
  limpia sin tocar los archivos de Telegram ni el índice.

## Windows 1.2.2

- Misma versión que Android para el buscador de actualizaciones.
- Sin cambios funcionales respecto a la 1.2.1.

## Descargas

En la página del release:

- `TGPlusDrive Setup 1.2.2.exe` (**instalador recomendado para Windows**)
- `TGPlusDrive 1.2.2.exe` (portable para Windows)
- `TGPlusDrive-android-1.2.2-universal.apk` (**cualquier teléfono**)
- `TGPlusDrive-android-1.2.2-arm64-v8a.apk` (teléfonos de 64 bits)
- `TGPlusDrive-android-1.2.2-armeabi-v7a.apk` (teléfonos ARM de 32 bits)
- `TGPlusDrive-android-1.2.2-x86_64.apk` (emuladores x86_64)
- `SHA256SUMS.txt`

> Los APK están firmados con la misma clave de publicación que la 1.1.x/1.2.x,
> así que se instalan encima sin perder la sesión. Los ejecutables de Windows
> siguen sin firma de código: SmartScreen puede avisar.
