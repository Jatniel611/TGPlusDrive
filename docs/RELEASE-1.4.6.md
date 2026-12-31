# TGPlusDrive 1.4.6 — Windows + Android

Reflejo **en segundos** de los archivos eliminados directamente desde la app de
Telegram, sin tener que pulsar «Escanear» ni reiniciar.

## Windows y Android 1.4.6

### Borrado en Telegram en tiempo real

- La app escucha los avisos de borrado de Telegram (`UpdateDeleteMessages` en
  Windows y `updateDeleteMessages` en Android) para la sesión de Mensajes
  guardados.
- En cuanto llega el aviso de que se borró un archivo (o una parte de un
  archivo dividido), el nodo desaparece de la lista al instante, se guarda una
  **lápida** y se sube el índice compartido para que el otro dispositivo también
  lo quite.
- Si el borrado se hace desde la propia app, el aviso no tiene efecto porque el
  nodo ya no existe.

### Respaldo automático (por si se pierde un aviso)

- **Windows**: cada 60 s se ejecuta en segundo plano la reconciliación rápida
  por filtros (~2–3 s). Si Telegram no reenvió algún aviso (por ejemplo tras
  reconectar), el nodo ausente se retira igualmente sin interacción del usuario.
- **Android**: mientras la app está visible (y al volver a ella) se hace un
  escaneo de Mensajes guardados como máximo cada ~1 minuto, además del escaneo
  inicial al abrir. Así también aparecen automáticamente los archivos enviados
  directamente a Telegram.
- Un fallo de red, una desconexión o un `FLOOD_WAIT` nunca elimina archivos: la
  reconciliación solo actúa cuando todos los filtros se completan sin errores.

### Sin regresiones

- Se mantienen intactos el contrato de índice único, las lápidas, la
  sincronización PC ↔ Android, el respaldo automático, el reproductor mpv en
  ventana propia, las credenciales enmascaradas y la apertura rápida de
  PDF/DOCX/TXT.

## Android 1.4.6

- Paridad de versión (`versionName 1.4.6`, `versionCode 13`, `minSdk 23`).
- APKs firmados con la misma clave para instalar encima de 1.4.5 conservando
  la sesión.
