# TGPlusDrive para Android

App **nativa para teléfonos** con la **misma apariencia que el PC**. No es un
port: Electron no corre en Android y `mpv.exe` tampoco, así que se comparte el
**contrato de datos** y el **sistema de diseño**, no el código de la interfaz.

Estado: **vista previa visual** (carpeta `android/`). La interfaz ya es la
definitiva en estructura y colores; los datos son de ejemplo hasta conectar
Telegram.

Verificado el 25/12/2026 en un emulador **Pixel 10 Pro** (Android 16, 1280×2856):
APK de depuración de ~11 MB, tema claro y oscuro, las diez paletas (recordadas
en `SharedPreferences`), buscador, navegación por carpetas, botón Atrás, barra de
selección opaca, renombrar, papelera y el selector de archivos del teléfono.
Capturas en `docs/screenshots/android-*.png`.

---

## 1. Qué se comparte con el PC

| Pieza | PC | Android |
|---|---|---|
| Paletas y colores | `shared/design-tokens.json` → `styles.css` (validado) | `shared/design-tokens.json` → `GdTokens.kt` |
| Iconos | `lucide-react` | mismos trazos convertidos a `ImageVector` (`Lucide.kt`) |
| Logo | `src/renderer/public/logo.png` | `res/drawable-nodpi/logo.png` + iconos de app |
| Índice | `tgplusdrive-index.json` en Mensajes guardados | el mismo, solo lectura al principio |
| Archivos | caption `TGPLUSDRIVE\|id\|nombre\|…` | el mismo |

Generadores (no editar los `.kt` a mano):

```powershell
npm.cmd run android:tokens   # valida el PC y escribe GdTokens.kt
npm.cmd run android:icons    # Lucide -> Lucide.kt
```

`android:tokens` **falla** si `styles.css` o `ACCENT_PALETTES` dejan de coincidir
con el JSON, para que las dos apps no se separen con el tiempo.

## 2. Aspecto

- **Colores**: fondo `#f8fafd` / `#12141a`, superficie `#ffffff` / `#20242b`,
  texto `#1f1f1f` / `#f1f5f9`, y el degradado radial suave del acento.
- **Tarjetas**: radio 16 dp, relleno 12 dp, miniatura de 96 dp, icono de 56 dp,
  nombre a 13 sp y tamaño a 10 sp. Las carpetas usan el acento con relleno al
  28 % (igual que `fill-gd-blue/25` en el PC).
- **Barra de selección**: opaca, con forma de píldora y sombra. Es el arreglo de
  la 1.0.1 del PC; aquí nace ya opaca.
- **Teléfono vertical**: barra inferior (Mi unidad · Recientes · Destacados ·
  Papelera · Ajustes) en vez del sidebar de 240 px.
- **Tablet y horizontal**: pendiente; se replicará el layout del PC
  (sidebar + rejilla).

## 3. Arquitectura prevista

```
  android/
    app/src/main/java/com/tgplusdrive/app/
    ui/                 Compose: pantallas, componentes, tema generado
    data/               modelo, índice local (Room o JSON), repositorio
    telegram/           TDLib: login, mensajes guardados, subida por partes
    media/              proxy HTTP local con Range + libVLC/Media3
    backup/             WorkManager + foreground service
```

- **TDLib** (oficial) para MTProto: login por QR y código, 2FA, subida por
  partes, `searchSavedMessages`, streaming por rangos. Requiere `api_id` y
  `api_hash` propios de la app Android (no reutilizar los del PC).
- **Sesión** cifrada con Android Keystore.
- **Reproducción**: libVLC (`org.videolan.libvlc`) por compatibilidad real de
  MKV/AC3/HEVC. Media3/ExoPlayer como alternativa ligera si el tamaño importa.
- **Archivos divididos**: servidor HTTP en `127.0.0.1` que une las partes y
  responde `Range`, igual que `mediaServer.ts`. Sin él no hay seek en un archivo
  de 4 GB.
- **Segundo plano**: `WorkManager` para la cola de subida y un
  `ForegroundService` mientras haya transferencia activa (Android duerme las
  apps y corta las subidas largas).

## 4. Contrato de datos

El índice que ya sube el PC a Mensajes guardados:

```json
{
  "_aviso": "NO BORRAR ESTE ARCHIVO…",
  "version": 1,
  "revision": 1302,
  "generatedAt": "2026-12-25T00:00:00.000Z",
  "nodes": [ { "id": "…", "name": "…", "kind": "file", "parentId": "…", "size": 0, "storage": { "parts": [] }, "createdAt": 0, "updatedAt": 0, "starred": false, "trashed": false } ],
  "settings": { "theme": "light", "view": "grid", "accent": "blue" },
  "backup": { "…": "configuración del respaldo automático" }
}
```

Reglas para no perder datos:

1. **Pull antes de push**: al abrir y antes de escribir, descargar el índice y
   comparar `revision`. Si el remoto es mayor, se adopta.
2. **Un editor a la vez**: la v1 móvil escribe el índice solo para operaciones
   propias (subir, renombrar, borrar) y lo hace con `revision + 1`.
3. **Fusión fina después**: cuando haya dos escritores frecuentes, fusionar por
   nodo con `updatedAt` y lápidas (`trashed`), no reemplazar el archivo entero.
4. **Nunca** deducir la organización solo de los captions: el caption identifica
   el archivo, el índice manda en nombres y carpetas.

## 5. Fases

| Fase | Contenido | Criterio de salida |
|---|---|---|
| 0 · Vista previa | UI con tokens e iconos compartidos, datos de ejemplo | Instalar el APK y ver la app como el PC || 1 · Motor | TDLib, login QR/código, índice de solo lectura, navegar y buscar | Ver tus carpetas reales en el teléfono |
| 2 · Archivos | Descargar, subir, reproducir video/audio, progreso | Un archivo de 1 GB se sube y se reproduce con seek |
| 3 · Respaldo | Fotos y videos de la cámara, segundo plano, reanudación | 100 fotos se respaldan con la pantalla apagada |
| 4 · Multidispositivo | Escritura del índice con revisión y fusión | PC y móvil editan sin perder cambios |
| 5 · Publicación | Firma, APK en GitHub, ficha de Play Store | Instalación limpia en 3 teléfonos distintos |

## 6. Riesgos conocidos

- **Códecs**: no todo MKV/AC3 se reproduce con ExoPlayer; de ahí libVLC.
- **Batería**: fabricantes agresivos (Xiaomi, Samsung, Huawei) matan servicios;
  hay que pedir exclusión de optimización y probarlo en equipos reales.
- **Play Store**: publicar un cliente de Telegram tiene requisitos de marca y de
  uso de la API; el APK directo en GitHub siempre es posible.
- **Tamaño**: libVLC suma 60–80 MB; usar *ABI splits* (arm64 principal).
- **Índice**: es un archivo único; dos escritores simultáneos se pisan. Ver §4.

## 7. Decisiones pendientes del autor

1. `api_id`/`api_hash` de Android en my.telegram.org.
2. Android mínimo: propuesta **8.0 (API 26)**.
3. Distribución: **APK en GitHub** primero y Play Store después.
4. Nombre del paquete definitivo: hoy `com.tgplusdrive.app` (igual que el appId
   del PC).
