# TGPlusDrive 1.1.1 — Windows + Android

Versión de mantenimiento centrada en **ampliar la compatibilidad de la app
Android** y añadir la **búsqueda de actualizaciones** desde el teléfono, con
paridad de versión en Windows.

## Android 1.1.1

- **Compatibilidad con más teléfonos**:
  - Nuevo APK para **ARM de 32 bits** (`armeabi-v7a`), que cubre teléfonos más
    antiguos y económicos que no podían instalar la 1.1.0.
  - **APK universal** adicional con las tres arquitecturas compatibles
    (`arm64-v8a`, `armeabi-v7a` y `x86_64`), para instalar sin elegir ABI.
  - Se mantienen los APK optimizados `arm64-v8a` (teléfonos modernos) y
    `x86_64` (emuladores).
  - **Android mínimo rebajado a 6.0 (API 23)**; TDLib recompilado para API 23 en
    las tres arquitecturas.
- **Buscar actualizaciones desde la app**:
  - Botón de actualizaciones en la **barra superior** (icono de paquete ámbar,
    con insignia cuando hay una versión nueva) y fila **Actualizaciones** en
    **Ajustes → Acerca de**.
  - Consulta GitHub Releases, compara versiones, muestra la fecha y las notas
    de la nueva versión y permite **Descargar** el APK adecuado para la ABI del
    dispositivo o abrir la página del release. Caché de 10 minutos y aviso
    claro si GitHub no responde.
  - El texto de versión de Ajustes ahora muestra la versión real de la app.
- Todo lo de la 1.1.0 se mantiene: TDLib, sincronización PC ↔ Android con índice
  único y lápidas, streaming con libVLC, subidas divididas en segundo plano,
  descargas directas a SAF, respaldo automático del teléfono, credenciales
  enmascaradas y tema/paletas.

## Windows 1.1.1

- Misma versión que Android para que el buscador de actualizaciones de ambos
  dispositivos apunte al mismo release. Sin cambios funcionales respecto a
  1.1.0: mpv en ventana propia, subida dividida, SHA-256, duplicados, respaldo
  automático, restauración de carpetas, búsqueda tolerante, multiperfil y
  actualizaciones.

## Descargas

En la página del release:

- `TGPlusDrive Setup 1.1.1.exe` (**instalador recomendado para Windows**)
- `TGPlusDrive 1.1.1.exe` (portable para Windows)
- `TGPlusDrive-android-1.1.1-universal.apk` (**cualquier teléfono**)
- `TGPlusDrive-android-1.1.1-arm64-v8a.apk` (teléfonos de 64 bits)
- `TGPlusDrive-android-1.1.1-armeabi-v7a.apk` (teléfonos ARM de 32 bits)
- `TGPlusDrive-android-1.1.1-x86_64.apk` (emuladores x86_64)
- `SHA256SUMS.txt`

> Los APK están firmados con la misma clave de publicación que la 1.1.0, así que
> se instalan encima sin perder la sesión. Los ejecutables de Windows siguen sin
> firma de código: SmartScreen puede avisar.
