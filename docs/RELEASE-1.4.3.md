# TGPlusDrive 1.4.3 - Windows + Android

Ajuste visual sobre 1.4.2: el degradado del fondo en **tema oscuro** ahora es
más sutil y suave, con predominio del negro oscuro. El **tema claro no cambia**.

## Windows y Android 1.4.3

### Fondo oscuro más sutil

- Se reducen las opacidades del degradado de acento en tema oscuro de
  0.42/0.26 a **0.17/0.09** sobre la base negro oscuro (`#050505`).
- El resultado mantiene un toque del color de acento elegido en la parte
  superior que se funde suavemente hacia negro, sin que el color domine la
  pantalla.
- El tema claro conserva exactamente sus valores (0.07/0.05).
- El cambio se mantiene sincronizado entre PC y Android mediante
  `shared/design-tokens.json` (`GdBackground` y `GdTokens.kt`).

### Sin regresiones

- Se mantienen el reproductor mpv en ventana propia, el contrato de datos con
  Android (índice único, lápidas, subidas divididas, SAF, respaldo), las
  credenciales enmascaradas y la protección de raíces de respaldo activas.
- APKs firmados con la misma clave (`e70b9a99…65d5`) para instalar encima de
  1.4.2 conservando la sesión.

## Android 1.4.3

- Paridad de versión (`versionName 1.4.3`, `versionCode 10`, `minSdk 23`).
- Hereda el degradado oscuro más sutil a través de los tokens de diseño
  compartidos.
