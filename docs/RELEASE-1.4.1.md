# TGPlusDrive 1.4.1 - Windows + Android

Versión de pulido para Windows: apertura rápida de PDF/DOCX/TXT, lectura de
texto plano y fondo con el degradado del color de acento (paridad con Android).
Android mantiene la misma versión para instalar encima sin perder la sesión.

## Windows 1.4.1

### Apertura rápida de PDF, DOCX y texto

- Se corrige la lentitud de la primera apertura después de arrancar. El
  **relleno de descripciones de Telegram** (`backfillNodeCaptions`) recorría en
  cada inicio todos los archivos sin descripción buscable (unos 1748 en una
  unidad grande) con 18 lotes secuenciales de `getMessages`, saturando la
  conexión MTProto durante decenas de segundos y bloqueando la primera apertura
  (hasta ~12 s en un PDF y ~28 s en un `.txt` de 295 KB).
- Ahora los mensajes ya comprobados se guardan en un archivo local del perfil
  (`caption-checked.json`), de modo que **no se vuelven a consultar en cada
  arranque**. El proceso se difiere unos segundos, usa pausas entre lotes, cachea
  los mensajes obtenidos y **cede la conexión** en cuanto hay una descarga,
  vista previa o stream en curso.
- Medición en el `.exe` empaquetado: primera apertura de PDF ~1 s (después
  ~0,2 s), DOCX ~0,3 s, `.txt` de 295 KB ~0,4 s; con el relleno todavía en
  marcha, todas las aperturas quedan por debajo de ~0,5 s.

### Vista previa de texto plano

- Doble clic o **Vista previa** abre `.txt`, `.md`, `.csv`, `.tsv`, `.json`,
  `.xml`, `.html`, `.css`, `.js`, `.ts`, `.tsx`, `.jsx`, `.py`, `.rs`, `.go`,
  `.java`, `.kt`, `.c`, `.cpp`, `.h`, `.sh`, `.yml`, `.yaml`, `.sql`, `.log`,
  `.ini`, `.conf`, `.toml`, `.bat`, `.ps1`, etc., además de cualquier archivo
  con MIME `text/*`. Los binarios se rechazan con un aviso claro.
- Modal integrado de solo lectura con tipografía monoespaciada, límite de
  **300 000 caracteres** (paridad con Android) y aviso de truncado. Para
  archivos grandes (más de 2 MiB) solo se pide a Telegram el **prefijo necesario
  por rangos** en lugar de descargar el archivo completo. Detecta BOM UTF-8 y
  UTF-16 (LE/BE).

### Fondo con el degradado del color de acento

- Toda la app usa el fondo `.gd-app-bg`: dos halos radiales del color de acento
  elegido con la misma geometría y opacidades que `GdGlowBackground` de Android
  (claro 0.07/0.05; oscuro 0.18/0.11).
- La barra lateral y la cabecera ahora son transparentes para dejar ver el
  degradado, y las pantallas de carga, bienvenida, inicio de sesión y
  credenciales usan el mismo fondo en vez de un gradiente fijo azul-verde.
- El degradado cambia al instante al elegir otra paleta en Apariencia, en tema
  claro y oscuro.

### Sin regresiones

- mpv sigue en su propia ventana; se mantienen el contrato de datos con Android
  (índice único, lápidas, subidas divididas, SAF, respaldo), las credenciales
  enmascaradas y la protección de raíces de respaldo activas.

## Android 1.4.1

- Paridad de versión (`versionName 1.4.1`, `versionCode 8`, `minSdk 23`), sin
  cambios funcionales respecto a 1.4.0: ya incluye el visor/editor de PDF con
  contraseñas, el visor nativo de `.docx`, la vista previa de texto plano y el
  degradado del color de acento.
- APKs firmados con la misma clave (`e70b9a99…65d5`) para instalar encima de
  1.4.0 conservando la sesión.
