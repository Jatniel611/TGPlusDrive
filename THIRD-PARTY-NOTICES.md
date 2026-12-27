# Avisos de terceros — TGPlusDrive

TGPlusDrive incluye y/o distribuye los siguientes componentes de terceros.
Cada uno conserva sus propios derechos de autor y licencia.

## Componentes empaquetados (se distribuyen con la app)

| Componente | Versión | Licencia | Proyecto |
| --- | --- | --- | --- |
| Electron | 34.5.8 | MIT | https://github.com/electron/electron |
| Chromium (incluido en Electron) | — | BSD-3-Clause y otras | https://www.chromium.org/ |
| Node.js (incluido en Electron) | — | MIT | https://nodejs.org/ |
| React | 18.3.1 | MIT | https://github.com/facebook/react |
| React DOM | 18.3.1 | MIT | https://github.com/facebook/react |
| GramJS (`telegram`) | 2.26.22 | MIT | https://github.com/gram-js/gramjs |
| `qrcode` | 1.5.4 | MIT | https://github.com/soldair/node-qrcode |
| `big-integer` | 1.6.52 | Unlicense | https://github.com/peterolson/BigInteger.js |
| `lucide-react` | 0.474.0 | ISC | https://github.com/lucide-icons/lucide |
| **mpv** | — | **GPLv2+ / LGPLv2.1+** | https://mpv.io/ |
| **qpdf** (proceso externo para cifrar/descifrar PDF) | 12.4.4 | **Artistic-2.0** | https://github.com/qpdf/qpdf |
| `pdfjs-dist` (visor de PDF) | 4.10.38 | Apache-2.0 | https://github.com/mozilla/pdf.js |
| `pdf-lib` (edición/construcción de PDF) | 1.17.1 | MIT | https://github.com/Hopding/pdf-lib |
| `@pdf-lib/fontkit` (fuentes Unicode en PDF) | 1.1.1 | MIT | https://github.com/Hopding/fontkit |
| `mammoth` (vista previa de .docx en PC) | 1.13.1 | BSD-2-Clause | https://github.com/mwilliamson/mammoth.js |
| `dompurify` (saneado del HTML de .docx) | 3.5.2 | MPL-2.0 OR Apache-2.0 | https://github.com/cure53/DOMPurify |
| Noto Sans Regular (fuente incrustada en PDF, PC) | — | SIL Open Font License 1.1 | https://github.com/notofonts/latin-greek-cyrillic |

### App Android (APK)

| Componente | Versión | Licencia | Proyecto |
| --- | --- | --- | --- |
| TDLib | 1.8.73 | Boost Software License 1.0 | https://github.com/tdlib/td |
| OpenSSL (enlazado en TDLib) | 3.x | Apache-2.0 | https://www.openssl.org/ |
| LibVLC-Android (`libvlc-all`) | 3.6.2 | LGPL-2.1 (y licencias de sus módulos) | https://code.videolan.org/videolan/vlc-android/ |
| Kotlin | 2.2.20 | Apache-2.0 | https://kotlinlang.org/ |
| Jetpack Compose / AndroidX | BOM 2025.09.00 | Apache-2.0 | https://developer.android.com/jetpack/androidx |
| WorkManager | 2.10.5 | Apache-2.0 | https://developer.android.com/jetpack/androidx/releases/work |
| ZXing Core | 3.5.3 | Apache-2.0 | https://github.com/zxing/zxing |
| PdfBox-Android | 2.0.27.0 | Apache-2.0 | https://github.com/TomRoush/PdfBox-Android |
| Android `PdfRenderer` (API del sistema) | API 21+ | Apache-2.0 (AOSP) | https://developer.android.com/reference/android/graphics/pdf/PdfRenderer |
| Noto Sans Regular (fuente incrustada en PDF) | — | SIL Open Font License 1.1 | https://github.com/notofonts/latin-greek-cyrillic |

El APK de Android incluye código nativo de TDLib/OpenSSL y de LibVLC. El código
fuente de TGPlusDrive está en este repositorio y el de sus componentes en los
enlaces anteriores.

El texto completo de la licencia SIL OFL 1.1 de Noto Sans se incluye en
`android/app/src/main/assets/fonts/OFL.txt` y dentro del APK en
`assets/fonts/OFL.txt`. PdfBox-Android se usa para leer/escribir anotaciones,
formularios y páginas de los PDF; la renderización en pantalla usa
`android.graphics.pdf.PdfRenderer` del propio sistema Android.

## Componentes de desarrollo (no se distribuyen)

| Componente | Versión | Licencia |
| --- | --- | --- |
| electron-vite | 3.1.0 | MIT |
| Vite | 6.4.5 | MIT |
| TypeScript | 5.9.3 | Apache-2.0 |
| Tailwind CSS | 3.4.19 | MIT |
| PostCSS | 8.5.32 | MIT |
| Autoprefixer | 10.6.2 | MIT |
| javascript-obfuscator | 5.10.0 | BSD-2-Clause |
| electron-builder | 26.18.0 | MIT |

---

## Aviso especial sobre mpv (GPL/LGPL)

TGPlusDrive **distribuye el binario `mpv.exe`** en `resources/mpv/` y lo ejecuta
como proceso externo (nunca enlazado dentro de la app). mpv es software libre
bajo GPLv2 o posterior (y partes bajo LGPLv2.1 o posterior).

Esto implica:

1. Debes incluir el texto de la licencia de mpv y el aviso de copyright de sus
   autores originales al distribuir el instalador.
2. Debes ofrecer el **código fuente correspondiente de mpv** (o un enlace al
   mismo) a quien reciba el binario. El código fuente oficial está en
   https://github.com/mpv-player/mpv y las versiones compiladas para Windows en
   https://sourceforge.net/projects/mpv-player-windows/files/.
3. Si modificas `mpv.exe` (por ejemplo con la aplicación de icono de
   `scripts/brand-mpv.cjs`), esa modificación también queda sujeta a la GPL.
   La aplicación del icono es un cambio de recursos; conserva el aviso de
   licencia y ofrece el binario modificado con su fuente/instrucciones.
4. La ejecución de mpv como proceso separado mediante `child_process` no
   convierte a TGPlusDrive en una obra derivada de mpv, pero la redistribución
   del binario sí activa las obligaciones anteriores.

### Compatibilidad con la licencia del proyecto

TGPlusDrive se distribuye bajo **GPL-3.0-or-later**, que es compatible con el
mpv GPLv2+ que se empaqueta. Por eso cada release debe publicar, junto a los
binarios:

- El **código fuente completo** de TGPlusDrive (o enlace al repositorio y al tag
  exacto de la versión).
- El texto de `LICENSE` (GPL-3.0).
- Este archivo de avisos.
- Instrucciones para obtener el fuente de mpv (`mpv-build`/enlaces oficiales).

Se recomienda que el repositorio sea público; así el requisito de "fuente
correspondiente" queda cubierto por el propio repo y sus releases.

---

## Aviso sobre qpdf

TGPlusDrive **distribuye el binario `qpdf.exe`** (y sus DLL de Visual C++)
en `resources/qpdf/` y lo ejecuta como proceso externo para descifrar PDFs
protegidos y para cifrar copias con AES-256. qpdf es software libre bajo
**Artistic-2.0**; su código fuente está en https://github.com/qpdf/qpdf y las
versiones oficiales para Windows en https://github.com/qpdf/qpdf/releases.

## Noto Sans Regular — SIL Open Font License 1.1

Texto completo de la licencia (también incluido en el APK en
`assets/fonts/OFL.txt`):

```
Copyright 2022 The Noto Project Authors (https://github.com/notofonts/latin-greek-cyrillic)

This Font Software is licensed under the SIL Open Font License, Version 1.1.
This license is copied below, and is also available with a FAQ at:
https://scripts.sil.org/OFL


-----------------------------------------------------------
SIL OPEN FONT LICENSE Version 1.1 - 26 February 2007
-----------------------------------------------------------

PREAMBLE
The goals of the Open Font License (OFL) are to stimulate worldwide
development of collaborative font projects, to support the font creation
efforts of academic and linguistic communities, and to provide a free and
open framework in which fonts may be shared and improved in partnership
with others.

The OFL allows the licensed fonts to be used, studied, modified and
redistributed freely as long as they are not sold by themselves. The
fonts, including any derivative works, can be bundled, embedded,
redistributed and/or sold with any software provided that any reserved
names are not used by derivative works. The fonts and derivatives,
however, cannot be released under any other type of license. The
requirement for fonts to remain under this license does not apply
to any document created using the fonts or their derivatives.

DEFINITIONS
"Font Software" refers to the set of files released by the Copyright
Holder(s) under this license and clearly marked as such. This may
include source files, build scripts and documentation.

"Reserved Font Name" refers to any names specified as such after the
copyright statement(s).

"Original Version" refers to the collection of Font Software components as
distributed by the Copyright Holder(s).

"Modified Version" refers to any derivative made by adding to, deleting,
or substituting -- in part or in whole -- any of the components of the
Original Version, by changing formats or by porting the Font Software to a
new environment.

"Author" refers to any designer, engineer, programmer, technical
writer or other person who contributed to the Font Software.

PERMISSION & CONDITIONS
Permission is hereby granted, free of charge, to any person obtaining
a copy of the Font Software, to use, study, copy, merge, embed, modify,
redistribute, and sell modified and unmodified copies of the Font
Software, subject to the following conditions:

1) Neither the Font Software nor any of its individual components,
in Original or Modified Versions, may be sold by itself.

2) Original or Modified Versions of the Font Software may be bundled,
redistributed and/or sold with any software, provided that each copy
contains the above copyright notice and this license. These can be
included either as stand-alone text files, human-readable headers or
in the appropriate machine-readable metadata fields within text or
binary files as long as those fields can be easily viewed by the user.

3) No Modified Version of the Font Software may use the Reserved Font
Name(s) unless explicit written permission is granted by the corresponding
Copyright Holder. This restriction only applies to the primary font name as
presented to the users.

4) The name(s) of the Copyright Holder(s) or the Author(s) of the Font
Software shall not be used to promote, endorse or advertise any
Modified Version, except to acknowledge the contribution(s) of the
Copyright Holder(s) and the Author(s) or with their explicit written
permission.

5) The Font Software, modified or unmodified, in part or in whole,
must be distributed entirely under this license, and must not be
distributed under any other license. The requirement for fonts to
remain under this license does not apply to any document created
using the Font Software.

TERMINATION
This license becomes null and void if any of the above conditions are
not met.

DISCLAIMER
THE FONT SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND,
EXPRESS OR IMPLIED, INCLUDING BUT NOT LIMITED TO ANY WARRANTIES OF
MERCHANTABILITY, FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT
OF COPYRIGHT, PATENT, TRADEMARK, OR OTHER RIGHT. IN NO EVENT SHALL THE
COPYRIGHT HOLDER BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER LIABILITY,
INCLUDING ANY GENERAL, SPECIAL, INDIRECT, INCIDENTAL, OR CONSEQUENTIAL
DAMAGES, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING
FROM, OUT OF THE USE OR INABILITY TO USE THE FONT SOFTWARE OR FROM
OTHER DEALINGS IN THE FONT SOFTWARE.
```

---

## Marcas

Telegram es una marca de Telegram FZ-LLC. TGPlusDrive no está afiliado,
patrocinado ni respaldado por Telegram. El uso de la API oficial de Telegram
está sujeto a sus Términos de Servicio: https://telegram.org/tos

Windows es una marca de Microsoft Corporation.
