# TGPlusDrive 1.0.3

Actualización de las 1.0.x centrada en la **sincronización con la app de
Android** y en dejar **un solo índice** en Mensajes guardados.

## Un solo índice en Mensajes guardados

- El PC y Android usan ya el mismo nombre exacto para el índice
  (`TGPlusDrive Index v1 — NO BORRAR / DO NOT DELETE`). Antes Android usaba un
  guion normal y podían quedar dos índices que no se reconciliaban.
- Al subir el índice se borran **todos los mensajes de índice anteriores**; en
  Mensajes guardados queda siempre uno solo.
- Antes de subir se lee siempre el índice remoto (pull-before-push), tanto al
  sincronizar como al pulsar la nube.

## Cambios hechos en el PC y en el teléfono a la vez

- **Fusión por archivo**: si el PC y el teléfono han cambiado cosas a la vez, se
  fusionan los nodos por `id` quedándose con la versión más reciente
  (`updatedAt`). En empate gana el equipo local. La revisión sube por delante de
  ambos para que el otro dispositivo la adopte.
- **Detección de cambios pendientes**: el PC guarda la última revisión
  sincronizada en `index.revision`. Los datos antiguos sin ese campo se tratan
  como pendientes de fusionar si su índice no coincide con el remoto, así no se
  pierden carpetas creadas en un lado.
- **Sincronización al volver a la ventana**: al enfocar el PC se vuelve a leer el
  índice remoto (con un pequeño retardo), de modo que lo que se haga en Android
  aparece sin pulsar nada.
- **Arreglo del error `ENOENT`**: Android ya no borra la copia local del índice
  que TDLib usa como ruta del mensaje enviado; si falta la caché, la vuelve a
  descargar en lugar de quedarse sin leer el índice.

## Mejoras en la app de Android (APK de depuración)

- **Miniaturas reales** en la rejilla para imágenes y videos (y PDF si Telegram
  las genera), con el icono como respaldo, igual que en el PC.
- **Auto-sincronización**: al volver a la app y cada 30 s mientras está visible,
  para que las carpetas o cambios hechos en el PC aparezcan solos.
- **Liberar caché local** ahora también cuenta y limpia las miniaturas.

## Notas

- Tus datos, carpetas, favoritos y respaldos se conservan.
- Limitación conocida: mandar algo a la **papelera** sí se propaga entre
  dispositivos, pero un **borrado definitivo** en un lado aún puede reaparecer si
  el otro conserva su copia al fusionar. Queda pendiente añadir lápidas de
  borrado.
- El ejecutable sigue sin firma de código; SmartScreen puede avisar la primera
  vez. Verifica el SHA-256 del release.
