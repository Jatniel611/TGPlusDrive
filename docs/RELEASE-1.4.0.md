# TGPlusDrive 1.4.0 - Windows + Android

Versión centrada en **documentos**: visor nativo de `.docx` en Android, vista
previa de `.docx` en Windows y **visor/editor de PDF completo en Windows** con
paridad funcional respecto a Android (incluidas contraseñas).

## Windows 1.4.0

### Visor y editor de PDF interno

- **Visor integrado** con renderizado `pdf.js` (sin WebView): zoom con botones
  y **Ajustar al ancho**, desplazamiento, salto de página, carga perezosa por
  página y **búsqueda de texto** tolerante a tildes y mayúsculas con salto al
  resultado.
- **Anotar y firmar**:
  - Resaltar, subrayar, tachar, lápiz, insertar texto (con tamaño) y notas
    adhesivas, con paleta de tinta y **deshacer**.
  - Firma dibujada con ratón o lápiz (pad con recorte automático), guardada en
    el equipo (`localStorage`) y colocada haciendo clic en la página; se puede
    cambiar en cualquier momento.
- **Formularios AcroForm**: detecta campos de texto, casillas, radios y listas,
  los muestra interactivos en modo **Ver** y en el panel **Formularios**, y guarda
  sus valores al exportar.
- **Organizador de páginas**: miniaturas, girar izquierda/derecha, reordenar,
  borrar, seleccionar y **extraer páginas** a un PDF nuevo, además de **añadir**
  uno o varios PDF al documento.
- **Contraseñas** (qpdf 12.4.4 incluido):
  - **Abrir PDF protegidos**: si el archivo está cifrado se pide la contraseña,
    con opción de mostrarla/ocultarla; contraseña incorrecta muestra «Contraseña
    incorrecta. Inténtalo de nuevo.». La copia de trabajo se descifra en
    temporal (el original de Telegram no se toca).
  - **Proteger con contraseña**: al guardar una copia o reemplazar el original
    se puede activar **Proteger con contraseña** (contraseña + repetir) con
    cifrado **AES-256**. Si el PDF ya venía protegido, la opción aparece
    activada con la contraseña usada; desactivarla guarda una copia sin cifrar.
- **Guardar en TGPlusDrive**: **Guardar copia** (nuevo archivo en la misma
  carpeta, nombre por defecto `"<nombre> (editado).pdf"`) o **Reemplazar
  original** (sube la nueva versión con el mismo nombre y manda el original a la
  papelera solo si la subida termina bien; si falla, el original queda intacto).
  El PDF resultante conserva el AcroForm y las anotaciones quedan incrustadas en
  el contenido de las páginas.

### Vista previa de `.docx`

- Doble clic o **Vista previa** en un `.docx` lo convierte a HTML con `mammoth`
  en el proceso principal, lo sanea con `DOMPurify` y lo muestra en el modal de
  vista previa con estilos de documento (títulos, listas, tablas, negritas,
  enlaces, imágenes). Los `.doc` antiguos siguen descargándose/abriéndose fuera.

### Otros

- Nueva dependencia empaquetada **qpdf** (`scripts/fetch-qpdf.cjs`,
  `npm run fetch:qpdf`, se descarga automáticamente en `predist`), `pdfjs-dist`,
  `pdf-lib`, `@pdf-lib/fontkit`, `mammoth` y `DOMPurify`;
  `THIRD-PARTY-NOTICES.md` actualizado.
- Sin cambios en mpv (sigue en ventana propia), subidas divididas, respaldo
  automático, lápidas, índice único ni credenciales enmascaradas.

## Android 1.4.0

### Visor nativo de `.docx` (solo lectura)

- Parser propio en Kotlin (`DocxParser.kt`, ZIP + XML del sistema, sin WebView ni
  dependencias externas) y visor a pantalla completa (`DocxViewer.kt`) con la
  paleta oscura del visor de PDF:
  - Títulos y jerarquía de estilos, párrafos con alineación, negrita, cursiva,
    subrayado, tachado, código, citas y enlaces.
  - Listas numeradas y con viñetas (niveles, números romanos/letras), tablas
    (incluidas celdas combinadas y encabezados), imágenes incrustadas, saltos
    de página y de línea.
  - **Búsqueda** tolerante a tildes y mayúsculas con resaltado, anterior/
    siguiente y salto al bloque.
- Doble clic abre el visor; **Abrir fuera** sigue disponible para abrir el
  archivo con otra app. Los `.doc` antiguos no cambian su comportamiento.

### Otros

- Se mantiene el visor/editor de PDF con contraseñas, el contrato de datos con
  el PC (índice único, lápidas, descargas SAF, subidas en partes, respaldo) y la
  misma firma de APK para instalar encima sin perder la sesión.

## Descargas

En la página del release:

- `TGPlusDrive.Setup.1.4.0.exe` (**instalador recomendado para Windows**)
- `TGPlusDrive.1.4.0.exe` (portable para Windows)
- `TGPlusDrive-android-1.4.0-universal.apk` (**cualquier teléfono**)
- `TGPlusDrive-android-1.4.0-arm64-v8a.apk` (teléfonos de 64 bits)
- `TGPlusDrive-android-1.4.0-armeabi-v7a.apk` (teléfonos ARM de 32 bits)
- `TGPlusDrive-android-1.4.0-x86_64.apk` (emuladores x86_64)
- `SHA256SUMS.txt`

> Los APK están firmados con la misma clave de publicación que 1.1.x–1.3.x, así
> que se instalan encima sin perder la sesión. Los ejecutables de Windows siguen
> sin firma de código: SmartScreen puede avisar.

## Terceros nuevos

- **qpdf 12.4.4** (Artistic-2.0), proceso externo para cifrar/descifrar PDF.
- **pdf.js (`pdfjs-dist`) 4.10.38** (Apache-2.0), renderizado en pantalla.
- **pdf-lib 1.17.1** y **@pdf-lib/fontkit 1.1.1** (MIT), edición y escritura.
- **mammoth 1.13.1** (BSD-2-Clause) y **DOMPurify 3.5.2** (MPL-2.0 OR
  Apache-2.0), vista previa de `.docx` en Windows.
- **Noto Sans Regular** (SIL OFL 1.1) embebida al insertar texto/notas en PDF
  (mismo aviso OFL en `THIRD-PARTY-NOTICES.md` y `assets/fonts/OFL.txt`).
