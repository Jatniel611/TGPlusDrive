# TGPlusDrive 1.0

La primera versión **estable** de TGPlusDrive. Después de varias betas, la app
queda con el formato de datos y las funciones asentadas: de aquí en adelante
las actualizaciones serán pequeñas, centradas en estabilidad, rendimiento y
correcciones.

## Qué incluye

**Almacenamiento y organización**

- Tu unidad vive en los **Mensajes guardados** de Telegram: sin cuotas, sin
  servidores intermedios y sin telemetría.
- Carpetas, renombrar, mover, cortar/pegar, papelera, favoritos y filtros por
  tipo (imagen, video, audio, texto, archivos).
- Buscador tolerante a tildes y al orden de las palabras.
- Hasta **4 cuentas** con inicio por teléfono o QR.

**Archivos grandes e integridad**

- Subida **dividida** por encima del límite de Telegram (2 GB gratis / 4 GB
  Premium), con reanudación y herramienta offline para recomponer partes.
- **SHA-256** al subir y al bajar; aviso de duplicados con *Sustituir* o
  *Subir copia*.
- Descarga y **restauración al PC** conservando toda la estructura de carpetas.

**Respaldo automático**

- Espeja una carpeta del PC a Telegram, detecta renombres por hash, se puede
  pausar y reanudar, y no borra en Telegram lo que borras en local.
- La carpeta de respaldo se distingue en la interfaz y está protegida contra
  borrados accidentales.

**Reproductor**

- **mpv** en ventana propia, con seek instantáneo gracias al servidor local con
  soporte `Range`. Video y audio, sin descargar el archivo completo.

**Apariencia y sistema**

- Tema claro/oscuro y **diez paletas de acento**, aplicadas a carpetas, menús y
  controles.
- Bandeja del sistema, inicio con Windows y caché local de miniaturas.
- Comprobador de actualizaciones desde GitHub Releases.

## A partir de ahora

Las versiones **1.0.x** serán actualizaciones pequeñas: correcciones, estabilidad
y mejoras de rendimiento. No habrá cambios bruscos en el formato de datos, así
que tus carpetas, favoritos y respaldos se conservan al actualizar.

## Requisitos y notas

- Windows 10 u 11.
- Cuenta de Telegram y credenciales `api_id`/`api_hash` de
  [my.telegram.org](https://my.telegram.org).
- El ejecutable **todavía no está firmado**: SmartScreen puede pedir
  confirmación la primera vez. Verifica el SHA-256 publicado en el release.
- Licencia **GPL-3.0-or-later**. El reproductor usa mpv (GPLv2+/LGPLv2.1+);
  consulta `THIRD-PARTY-NOTICES.md`.
- Los archivos se guardan en Telegram, que puede acceder a ellos: no es
  cifrado de extremo a extremo. La sesión local sí se cifra con DPAPI.
