# Simulador ASIR — Proyecto Android (APK)

Este proyecto empaqueta el Simulador ASIR (`v6-corregido`) en una aplicación Android mediante `WebView` e incluye un flujo automático de GitHub Actions para compilar el `.apk` sin instalar Android Studio.

## Cómo generar el APK en GitHub
1. Crea un repositorio privado nuevo en https://github.com/new
2. Descomprime este `.zip` y sube todos los archivos (incluyendo la carpeta oculta `.github`).
3. Ve a la pestaña **Actions** del repositorio y abre el flujo **Compilar APK Simulador ASIR**.
4. Cuando termine (2–3 min), entra en la ejecución y descarga el artefacto **Simulador-ASIR-APK** (contiene `app-debug.apk`).
