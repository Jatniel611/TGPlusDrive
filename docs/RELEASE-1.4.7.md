# TGPlusDrive 1.4.7 — Windows + Android

Los archivos enviados **manualmente** a Mensajes guardados de Telegram aparecen
en la app **casi al instante**, igual que ya ocurría con los borrados desde
1.4.6.

## Windows y Android 1.4.7

### Archivo nuevo en Telegram en tiempo real

- La app escucha la llegada de mensajes multimedia nuevos a Mensajes guardados
  (`updateNewMessage` en Android; evento de mensaje nuevo de GramJS en Windows).
- Al enviar un archivo, foto, video o audio desde la app de Telegram, el nodo se
  añade a la lista en segundos, sin pulsar «Escanear», y se publica el índice
  para que el otro dispositivo también lo vea.
- Se ignoran los mensajes internos de la propia app (`TGPLUSDRIVE|...`), el
  índice compartido y la herramienta de recuperación, que ya se gestionan por su
  propio flujo (no se duplican nodos).
- En Windows el aviso dispara una comprobación de los últimos mensajes (una
  sola petición, ~0,2 s), agrupando ráfagas con un debounce corto.
- En Android el mensaje se convierte directamente en nodo al vuelo (documentos,
  fotos, video, audio, animaciones y notas de voz).

### Respaldo automático

- Si el evento se pierde (por ejemplo tras reconectar), **Windows** recoge los
  archivos nuevos recientes en la reconciliación de cada 60 s y al abrir el
  perfil; **Android** lo hace en el escaneo periódico de ~1 min y al volver a la
  app.
- Un error de red o un `FLOOD_WAIT` nunca elimina nodos ni crea duplicados.

### Comprobador de actualizaciones más resistente

- Si la API pública de GitHub limita las peticiones (60/hora por IP, error 403 o
  429), la app usa como respaldo el feed Atom público de releases, que no tiene
  ese límite, para seguir detectando la última versión y abrir su página de
  descarga.

### Sin regresiones

- Se mantienen intactos el contrato de índice único, las lápidas, la
  sincronización PC ↔ Android, el borrado en tiempo real de 1.4.6, el respaldo
  automático, el reproductor mpv en ventana propia, las credenciales
  enmascaradas y la apertura rápida de PDF/DOCX/TXT.

## Android 1.4.7

- Paridad de versión (`versionName 1.4.7`, `versionCode 14`, `minSdk 23`).
- APKs firmados con la misma clave para instalar encima de 1.4.6 conservando la
  sesión.
