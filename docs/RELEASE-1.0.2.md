# TGPlusDrive 1.0.2

Pequeña actualización de las 1.0.x centrada en las credenciales de la API de
Telegram.

## Gestión de credenciales desde Configuración

- Al abrir **Configuración** ahora hay un apartado **Cuenta y credenciales** con
  un nuevo bloque **Credenciales de la API**.
- Las claves se muestran **parcialmente** por seguridad (por ejemplo
  `api_id 1234••••` y `api_hash 1a2b••••••••3f4e`); el `api_hash` completo ya
  nunca llega a la interfaz.
- **Reemplazar**: permite introducir un `api_id` y un `api_hash` nuevos sin
  salir de la app.
- **Eliminar**: pide confirmación, borra las credenciales guardadas y cierra la
  sesión activa para volver a introducirlas. Tus archivos en Telegram no se
  tocan.

## Inicio de sesión

- La primera vez se piden `api_id` y `api_hash` como siempre (se guardan
  cifrados con DPAPI en tu equipo).
- Después, entrar y salir de la app **ya no vuelve a pedir esas credenciales**;
  el inicio de sesión las toma directamente de las guardadas.

## Notas

- Tus datos, carpetas, favoritos y respaldos se conservan: no hay cambios en el
  formato del índice.
- El ejecutable sigue sin firma de código; SmartScreen puede avisar la primera
  vez. Verifica el SHA-256 del release.
