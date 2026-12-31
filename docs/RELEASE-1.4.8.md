# TGPlusDrive 1.4.8 — Windows + Android

Corrección de un fallo de indexado: los enlaces guardados en Mensajes
guardados (con vista previa de página web) aparecían como una imagen `.jpg`
fantasma que parpadeaba en la lista.

## Causa

En Windows, al leer los mensajes recientes de Mensajes guardados se usaban los
getters `message.photo` / `message.document` de GramJS. Esos getters también
devuelven la foto o el documento de la **vista previa de un enlace**
(`MessageMediaWebPage`), así que un mensaje de texto con una URL (por ejemplo
`https://www.themoviedb.org/tv/...`) se indexaba como si fuera una imagen
`foto_<fecha>_<id>.jpg`.

Después, la reconciliación de cada minuto recorre los filtros de fotos,
documentos, videos y audio, donde ese mensaje de texto no aparece, y retiraba el
nodo con lápida. En el siguiente ciclo la comprobación de recientes volvía a
añadirlo: de ahí el parpadeo (aparece → desaparece → vuelve a aparecer) y la
imagen fantasma asociada al enlace.

## Solución

- Windows: solo se indexan adjuntos reales (`MessageMediaPhoto` o
  `MessageMediaDocument`), nunca la vista previa de un enlace. Se aplica al
  escaneo completo, a la comprobación de mensajes recientes y al aviso de
  archivo nuevo en tiempo real.
- Los nodos fantasma ya creados por versiones anteriores se retiran solos en la
  siguiente reconciliación (en ~1 minuto) y ya no vuelven a aparecer.
- Android ya ignoraba las vistas previas de enlaces (TDLib las entrega como
  `messageText` con `web_page`), así que no tenía este fallo; se sube la versión
  por paridad.

## Sin regresiones

- Se mantienen el borrado y la aparición de archivos nuevos en tiempo real
  (1.4.6/1.4.7), el índice único, las lápidas, la sincronización PC ↔ Android,
  el respaldo automático, mpv en ventana propia, las credenciales enmascaradas
  y la apertura rápida de PDF/DOCX/TXT.

## Android 1.4.8

- Paridad de versión (`versionName 1.4.8`, `versionCode 15`, `minSdk 23`).
- APKs firmados con la misma clave para instalar encima de 1.4.7 conservando la
  sesión.
