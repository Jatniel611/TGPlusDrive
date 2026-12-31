# TGPlusDrive 1.4.9 — Windows + Android

Corrección del archivo fantasma que reaparecía cada pocos minutos en la app y
en Mensajes guardados después de eliminarlo (`TGPLUSDRIVE|<id>|<archivo>`).

## Causa

Se juntaron tres comportamientos:

1. Al eliminar un archivo en la app se añade una **lápida** (marca de borrado) y
   se pide a Telegram que borre el mensaje. Si el borrado de Telegram fallaba
   por red o `FLOOD_WAIT`, el error se ignoraba en silencio y el mensaje seguía
   en Mensajes guardados.
2. El escaneo de recientes (PC) y el escaneo periódico (Android) volvían a leer
   ese mensaje con caption `TGPLUSDRIVE|<id>|<nombre>` y **recreaban el nodo con
   el mismo id**, sin comprobar que ya tenía lápida. Por eso reaparecía en la
   app una y otra vez.
3. El respaldo automático (carpeta del PC o del teléfono) veía que el nodo había
   desaparecido y, como no estaba marcado como «omitido» si el borrado venía del
   otro dispositivo, volvía a **subir el archivo a Telegram**; después el escaneo
   lo indexaba de nuevo. Así se cerraba el ciclo.

## Solución

- Las lápidas ahora prevalecen: ni el escaneo completo, ni el de recientes, ni
  el periódico de Android vuelven a añadir un nodo cuyo id esté borrado. Al
  cargar la VFS también se limpian los nodos fantasma que ya existían y se
  borra su mensaje huérfano de Mensajes guardados; los escaneos periódicos
  retiran además cualquier mensaje interno cuyo nodo ya tenga lápida.
- El escaneo rápido de recientes ya no indexa los mensajes internos de la propia
  app (`TGPLUSDRIVE|...`): esos archivos solo entran por su flujo de subida.
- El respaldo automático del PC y el de Android detectan la lápida de la entrada
  del manifiesto y la marcan como omitida en vez de volver a subir el archivo.
  Solo se re-sube si el archivo cambia de contenido. También se incorporan los
  `skipped` que llegan por el índice desde el otro dispositivo.
- El borrado en Telegram ahora reintenta hasta 3 veces antes de darse por
  perdido, tanto en Windows como en Android, para que el mensaje desaparezca de
  Mensajes guardados aunque haya un fallo temporal de red.

## Sin regresiones

- Se mantienen el borrado y la aparición de archivos nuevos en tiempo real, el
  índice único, las lápidas sincronizadas PC ↔ Android, el respaldo automático,
  mpv en ventana propia, las credenciales enmascaradas y la apertura rápida de
  PDF/DOCX/TXT.

## Android 1.4.9

- Paridad de versión (`versionName 1.4.9`, `versionCode 16`, `minSdk 23`).
- APKs firmados con la misma clave para instalar encima de 1.4.8 conservando la
  sesión.
