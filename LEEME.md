# SunnyHome – app Android

Tu `index.html` empaquetado en una app Android (WebView + permisos nativos).
Ubicación, cámara, micrófono, subir archivos y notificaciones funcionan de forma nativa.

## Opción A – sin instalar nada (GitHub Actions)
1. Crea un repositorio en GitHub y sube TODO el contenido de esta carpeta (incluida `.github`).
2. Pestaña **Actions → Build APK → Run workflow** (o se lanza solo al subir).
3. Al terminar, abre la ejecución y descarga **SunnyHome-apk** (contiene `app-release.apk`).
4. Pásalo al celular e instálalo (permite "instalar apps de esta fuente").

## Opción B – Android Studio
Abrir la carpeta → esperar el Sync → **Build → Build APK(s)**.
O por terminal: `./gradlew assembleRelease` → `app/build/outputs/apk/release/`.

## Actualizar la app web
Reemplaza `app/src/main/assets/index.html`, sube `versionCode` en `app/build.gradle.kts` y vuelve a compilar.

## Notas
- La app se sirve desde `https://appassets.androidplatform.net` (origen seguro, necesario para GPS/cámara). Los datos guardados (localStorage) viven en ese origen.
- Firmado con clave debug: sirve para instalar directo. Para Play Store crea tu keystore.
- Las notificaciones salen mientras la app está abierta o en segundo plano reciente (la web las genera con su propio temporizador).
- Descargas tipo `blob:` no están soportadas (las http sí).
