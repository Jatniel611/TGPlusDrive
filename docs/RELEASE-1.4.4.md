# TGPlusDrive 1.4.4 - Windows + Android

Corrección de los archivos eliminados manualmente desde **Mensajes guardados**
de Telegram. Antes seguían apareciendo en la app aunque su mensaje ya no
existía, y al abrirlos fallaban.

## Windows y Android 1.4.4

### Archivos ausentes en Telegram

- La app ahora comprueba que los mensajes que respaldan cada archivo sigan
  existiendo en Mensajes guardados.
- Si Telegram confirma que un mensaje (o una parte de un archivo dividido) fue
  borrado manualmente, el nodo se elimina de la VFS con una **lápida** y el
  cambio se propaga al índice compartido para que desaparezca también en el
  otro dispositivo.
- Un error de red, de conexión o un `FLOOD_WAIT` nunca elimina nodos.
- Se mantienen intactos el contrato de índice único, las lápidas, la
  sincronización PC ↔ Android, el respaldo automático y el borrado desde la
  papelera.

### Windows

- La reconciliación se ejecuta al abrir el perfil (diferida y cediendo la
  conexión si el usuario está abriendo archivos), al usar el escaneo manual y
  cuando falla una apertura, descarga o vista previa porque el archivo ya no
  existe en Telegram.

### Android

- Si TDLib devuelve que el mensaje ya no existe al abrir o guardar un archivo,
  el nodo se retira con lápida y se programa la sincronización del índice.

## Android 1.4.4

- Paridad de versión (`versionName 1.4.4`, `versionCode 11`, `minSdk 23`).
- APKs firmados con la misma clave para instalar encima de 1.4.3 conservando
  la sesión.

## Sin regresiones

- Se mantienen el reproductor mpv en ventana propia, las vistas previas y el
  editor de PDF/DOCX, las credenciales enmascaradas y la protección de raíces
  de respaldo activas.
