# TGPlusDrive · Android

App nativa (Kotlin + Jetpack Compose) con la **misma apariencia que la versión
de PC**. Esta primera entrega es la **vista previa visual**: la interfaz completa
con datos de ejemplo, todavía sin Telegram.

| Claro | Oscuro | Selección |
|---|---|---|
| ![](../docs/screenshots/android-light.png) | ![](../docs/screenshots/android-dark.png) | ![](../docs/screenshots/android-selection.png) |

*(Capturas del emulador Pixel 10 Pro; el tema y el acento se cambian en Ajustes.)*

## Abrir

Con Android Studio: `File → Open…` y elige esta carpeta (`android/`).

Por línea de comandos (Windows):

```powershell
cd android
$env:JAVA_HOME = 'C:\Program Files\Android\Android Studio\jbr'
.\gradlew.bat assembleDebug
```

El APK queda en `app\build\outputs\apk\debug\app-debug.apk`. Para instalarlo:

```powershell
adb install -r app\build\outputs\apk\debug\app-debug.apk
```

`local.properties` (ruta del SDK) **no** se versiona: Android Studio lo crea solo.

## Qué se puede probar

- Rejilla de carpetas y archivos con los colores e iconos del PC.
- Barra inferior: Mi unidad, Recientes, Destacados, Papelera y Ajustes.
- Selección: pulsación larga en una tarjeta → barra flotante **opaca**
  (descargar, destacar, renombrar, papelera, cerrar).
- Buscador tolerante a tildes y mayúsculas.
- Ajustes: tema claro/oscuro y las **diez paletas** de acento. El tema y el
  acento se recuerdan al cerrar la app (el resto del estado es de ejemplo).
- Botón `+`: abre el selector de archivos del teléfono y añade el archivo a la
  vista (todavía no lo sube).
- Botón **Atrás** del teléfono: quita la selección, limpia el buscador, sube de
  carpeta o vuelve a Mi unidad; solo sale de la app cuando ya estás en la raíz.

## Aspecto compartido

Los colores no se copian a mano:

```powershell
npm.cmd run android:tokens   # shared/design-tokens.json -> GdTokens.kt
npm.cmd run android:icons    # Lucide -> Lucide.kt
```

`android:tokens` también valida que `src/renderer/src/styles.css` y
`ACCENT_PALETTES` sigan coincidiendo con el JSON. Si alguien cambia un color en
el PC y no en los tokens, el comando falla.

## Requisitos

- Android Studio (incluye el JDK 21 en `jbr`).
- SDK de Android 36 (`platforms;android-36`) y Build-Tools 36.
- Android 8.0 (API 26) o superior en el teléfono.

## Siguiente paso

Conectar Telegram con **TDLib** y leer el índice real (`nodes/settings/backup`)
para mostrar las carpetas de verdad. El plan completo está en
[`../docs/ANDROID.md`](../docs/ANDROID.md).
