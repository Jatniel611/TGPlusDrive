# TGPlusDrive 1.4.2 - Windows + Android

Versión de pulido visual en Windows y Android: en **tema oscuro** el fondo va
del color de acento elegido a negro oscuro. El **tema claro no cambia**.

## Windows y Android 1.4.2

### Fondo oscuro con degradado al negro

- En tema oscuro, el fondo de toda la app (`.gd-app-bg` en Windows y
  `GdGlowBackground` en Android) usa una base negro oscuro (`#050505`) con el
  degradado radial del color de acento elegido (azul, celeste, verde, lima,
  ámbar, naranja, rojo, rosado, morado o negro).
- Las opacidades del degradado en oscuro pasan a 0.42/0.26 para que el acento
  se aprecie con claridad y se funda hacia negro en el resto de la pantalla.
- El tema claro mantiene exactamente sus colores y opacidades (0.07/0.05).
- La geometría y los valores se comparten entre PC y Android mediante
  `shared/design-tokens.json`; `npm.cmd run android:tokens` sigue validando la
  paridad y genera `GdTokens.kt`.
- Se actualizan las pantallas de carga, bienvenida, inicio de sesión y
  credenciales al nuevo fondo oscuro para que no quede ningún bloque gris
  opaco encima del degradado.

### Sin regresiones

- mpv sigue en su propia ventana; se mantienen el contrato de datos con Android
  (índice único, lápidas, subidas divididas, SAF, respaldo), las credenciales
  enmascaradas y la protección de raíces de respaldo activas.
- APKs firmados con la misma clave (`e70b9a99…65d5`) para instalar encima de
  1.4.1 conservando la sesión.

## Android 1.4.2

- Paridad de versión (`versionName 1.4.2`, `versionCode 9`, `minSdk 23`).
- El fondo oscuro de Android hereda el nuevo degradado del acento a negro
  oscuro a través de los tokens de diseño compartidos.
