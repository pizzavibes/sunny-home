# Notificaciones push (Firebase) – guía de configuración

Con esto los avisos llegan **aunque la app esté cerrada**: mensajes, notas de la nevera, fotos, respuesta a la pregunta del día y **llamadas**.
Los recordatorios de la pregunta del día y de tareas los dispara Android con una alarma (no necesitan Firebase).
Se hace una sola vez. Firebase es gratis para esto.

## 1. Firebase
1. Entra a https://console.firebase.google.com → **Crear proyecto** (sin Analytics).
2. En el proyecto: **Agregar app → Android**. Nombre del paquete: `com.sunnyhome.app` → Registrar.
3. Descarga **google-services.json** y súbelo a GitHub en la carpeta **app/** (queda `app/google-services.json`).
   (Ese archivo no es secreto; sí puede ir en el repositorio.)
4. **Configuración del proyecto (⚙️) → Cuentas de servicio → Generar nueva clave privada**. Se descarga un `.json`.
   ⚠️ **Ese sí es secreto: no lo subas a GitHub.** Solo va en Supabase (paso 2).

## 2. Supabase
1. **Edge Functions → Create a new function** llamada `push`. Pega el contenido de `server/functions/push/index.ts` y despliega.
   En los ajustes de esa función **desactiva "Verify JWT"** (la función valida ella misma).
2. **Edge Functions → Secrets**, agrega:
   - `FCM_SERVICE_ACCOUNT` = el contenido COMPLETO del `.json` del paso 1.4
   - `PUSH_SECRET` = una clave larga inventada por ti (ej. 40 letras y números)
3. **SQL Editor**: abre `server/push.sql`, cambia `TU_SECRETO` por la misma clave de `PUSH_SECRET`, y ejecútalo.

## 3. App
1. Sube el proyecto actualizado a GitHub (con `app/google-services.json`) y compila el APK (Actions → Build APK).
2. Sube el nuevo `index.html` a Cloudflare.
3. Instala el APK en **los dos** celulares, ábrela, inicia sesión y acepta el permiso de notificaciones.
4. Prueba: cierra la app en un celular y escribe un mensaje desde el otro.

## Si no llega
- Supabase → Edge Functions → push → **Logs** (errores de FCM o de permisos).
- Supabase → Table editor → `push_tokens`: debe haber una fila por celular. Si no hay, falta ejecutar `push.sql` o el APK no tiene `google-services.json`.
- Ajustes de Android → Apps → SunnyHome → Batería → **Sin restricciones** (algunos fabricantes bloquean los push).
