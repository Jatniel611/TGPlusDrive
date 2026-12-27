# TGPlusDrive 1.3.0 - Windows + Android

Versión centrada en el **visor/editor de PDF interno de Android**: un editor
completo, offline, gratuito y sin anuncios integrado en la app, sin WebView y
sin depender de otra aplicación. Windows mantiene la misma versión para el
buscador de actualizaciones, sin cambios funcionales.

## Android 1.3.0

### Visor y editor de PDF interno

- **Visor propio a pantalla completa**: renderizado con `PdfRenderer` del
  sistema, zoom con pinch y doble toque, botones +/−, desplazamiento, salto a
  página, rotación temporal de vista y búsqueda de texto (tolerante a tildes y
  mayúsculas) con salto al resultado.
- **Anotar y firmar**:
  - Resaltar, subrayar, tachar, lápiz, insertar texto y notas adhesivas, con
    paleta de tinta y **deshacer**.
  - Firma dibujada en un panel táctil, guardada en el dispositivo y colocada
    tocando la página; se puede cambiar en cualquier momento.
- **Formularios AcroForm**: detecta los campos del PDF (texto, casillas, radios
  y listas), los marca con un contorno sutil y permite rellenarlos tocándolos o
  desde el panel **Formularios**.
- **Organizador de páginas**: miniaturas, girar izquierda/derecha, reordenar,
  borrar, seleccionar y **extraer páginas** a un PDF nuevo, además de **añadir**
  otro PDF al documento.
- **Contraseñas**:
  - **Abrir PDF protegidos**: al abrir un PDF cifrado se pide la contraseña, con
    opción de mostrarla/ocultarla. Si es incorrecta se avisa y se puede volver a
    intentar; si se cancela, queda la pantalla de error con **Escribir
    contraseña**, **Abrir fuera** y **Cerrar**. La copia de trabajo se descifra
    en la caché local (el archivo original de Telegram no se modifica) para que
    el visor, la búsqueda, la edición y el organizador funcionen con normalidad.
  - **Proteger con contraseña**: al guardar una copia o reemplazar el original
    se puede activar **Proteger con contraseña** (contraseña + repetir). El PDF
    se cifra con **AES-256** y pedirá esa contraseña al abrirse. Si el PDF ya
    venía protegido, la opción aparece activada con la contraseña usada;
    desactivarla guarda una copia sin cifrar.
- **Guardar en TGPlusDrive**: **Guardar copia** (crea un archivo nuevo en la
  misma carpeta) o **Reemplazar el archivo original** (sube la nueva versión con
  el mismo nombre y manda el original a la papelera al terminar; si falla la
  subida, el original queda intacto). La subida continúa en segundo plano.
- **Abrir fuera** sigue disponible en el menú como alternativa con otra app.

### Otros

- Iconos de la interfaz de Android regenerados con Lucide para las nuevas
  herramientas del PDF.
- Se mantiene intacto el contrato de datos con el PC y Android: índice único,
  lápidas, descargas SAF, subidas en partes, respaldo automático y credenciales
  enmascaradas.

## Windows 1.3.0

- Misma versión que Android para el buscador de actualizaciones.
- Sin cambios funcionales respecto a la 1.2.2 (mpv sigue en ventana propia).

## Descargas

En la página del release:

- `TGPlusDrive Setup 1.3.0.exe` (**instalador recomendado para Windows**)
- `TGPlusDrive 1.3.0.exe` (portable para Windows)
- `TGPlusDrive-android-1.3.0-universal.apk` (**cualquier teléfono**)
- `TGPlusDrive-android-1.3.0-arm64-v8a.apk` (teléfonos de 64 bits)
- `TGPlusDrive-android-1.3.0-armeabi-v7a.apk` (teléfonos ARM de 32 bits)
- `TGPlusDrive-android-1.3.0-x86_64.apk` (emuladores x86_64)
- `SHA256SUMS.txt`

> Los APK están firmados con la misma clave de publicación que la 1.1.x/1.2.x,
> así que se instalan encima sin perder la sesión. Los ejecutables de Windows
> siguen sin firma de código: SmartScreen puede avisar.

## Terceros

- **PdfBox-Android 2.0.27.0** (Apache-2.0) para leer y escribir anotaciones,
  formularios, páginas y cifrado de los PDF.
- **PdfRenderer** de Android (AOSP, Apache-2.0) para dibujar las páginas.
- **Noto Sans Regular** (SIL OFL 1.1) embebida cuando se inserta texto nuevo;
  aviso en `assets/fonts/OFL.txt` dentro del APK.
