# TGPlusDrive 1.4.5 — Windows + Android

Corrección de dos fallos detectados en la 1.4.4: los archivos enviados
directamente a **Mensajes guardados** de Telegram no aparecían al escanear
hasta reiniciar, y los archivos borrados manualmente en Telegram seguían
visibles aunque se escaneara o se reiniciara la app.

La causa era que la comprobación de archivos ausentes tardaba minutos (la
consulta de mensajes por lotes de 100 ids podía bloquearse 5–30 s por lote) y
en Windows el escaneo esperaba a esa comprobación antes de actualizar la
interfaz y subir el índice. En Android no había un escaneo real de Mensajes
guardados: solo se sincronizaba el índice del PC.

## Windows y Android 1.4.5

### Archivos nuevos enviados directamente a Telegram

- El escaneo indexa los archivos nuevos (documentos, fotos, videos y audio)
  igual que antes (`TGPLUSDRIVE|<id>|<nombre>` y archivos divididos en partes).
- La interfaz se actualiza **en cuanto termina el escaneo**, sin esperar a la
  reconciliación de archivos ausentes.
- Tras el escaneo se sube el índice compartido para que el otro dispositivo
  reciba los cambios al instante.

### Archivos borrados manualmente en Telegram

- La reconciliación ahora usa los mismos cuatro filtros que el escaneo
  (documentos, fotos, videos y audio). Tarda unos **2–3 segundos** en lugar de
  más de dos minutos y no sufre las esperas de la consulta por lotes de ids.
- Si Telegram confirma que el mensaje (o una parte de un archivo dividido) ya
  no existe, el nodo se elimina con una **lápida** y se sincroniza en el índice
  compartido, así que desaparece también en el otro dispositivo.
- Solo se retiran nodos si todos los filtros se recorrieron completos y sin
  errores. Un fallo de red, una desconexión o un `FLOOD_WAIT` nunca elimina
  archivos.

### Android

- El botón de sincronizar (nube de la barra superior y **Ajustes → Índice y
  archivos en Telegram**) ahora **también escanea Mensajes guardados**: añade
  los archivos enviados directamente a Telegram y retira los nodos cuyo mensaje
  se borró a mano.
- Al abrir la app se hace un escaneo de fondo (después de cargar el índice)
  para que los cambios hechos en Telegram se reflejen sin pulsar nada.
- Se respetan el contrato de índice único, las lápidas, las partes de archivos
  divididos y la sincronización PC ↔ Android.

### Windows

- El escaneo manual tarda unos segundos y muestra los archivos nuevos en la
  interfaz de inmediato.
- Al abrir un perfil, la reconciliación inicial empieza antes (~2 s) y termina
  en pocos segundos, por lo que un archivo borrado en Telegram desaparece de la
  lista sin necesidad de reiniciar ni volver a escanear.

## Android 1.4.5

- Paridad de versión (`versionName 1.4.5`, `versionCode 12`, `minSdk 23`).
- APKs firmados con la misma clave para instalar encima de 1.4.4 conservando
  la sesión.

## Sin regresiones

- Se mantienen intactos el índice único, las lápidas, la sincronización
  bidireccional PC ↔ Android, el respaldo automático, el reproductor mpv en
  ventana propia, las credenciales enmascaradas y la apertura rápida de
  PDF/DOCX/TXT.
