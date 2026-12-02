# Nodo for ASIR — App Android

App de estudio para 2º ASIR (antes «Simulador ASIR»). El paquete interno sigue siendo `com.asir.simulador` para que las actualizaciones se instalen encima sin perder datos.

App Android que empaqueta el simulador `simulador_asir_marta_cleiton_luis-v12_4.html`
(copiado como `app/src/main/assets/index.html`) e integra funciones nativas.

## Funciones de la app (v2.0)
- **Firma fija propia** (`keystore/`, `keystore.properties`): las nuevas versiones se instalan encima sin perder datos.
  ⚠️ Guarda una copia de `keystore/` y `keystore.properties` en un lugar seguro. Si se pierden, la siguiente
  versión no podrá instalarse encima de esta. **No los subas a GitHub** (están en `.gitignore`).
- **Copia automática** de cada usuario al salir de la app en `Descargas/SimuladorASIR/Copias automaticas` (últimos 7 días).
- **Exportar y compartir**: las exportaciones (.json/.md) se guardan en `Descargas/SimuladorASIR` y abren el menú de compartir.
- **Abrir/compartir un .json** con la app → se importa directamente.
- **Pantalla siempre encendida** durante un simulacro en curso.
- **Recordatorio diario** con el plan de repaso (por defecto a las 17:00, configurable en Perfil → Ajustes de la app).
- **Accesos directos** del icono: Plan de hoy, Mis fallos, Simulacro 50.
- **Vibración** al corregir (desactivable) y **deslizar** para pasar de pregunta.
- Sin atajos de teclado en la interfaz (no hay teclado físico).
- Icono adaptativo, pantalla de inicio y barras del sistema a juego. Botón Atrás que cierra la ventana abierta.

## Compilar
- **Release firmada (recomendada):** `gradle assembleRelease` con JDK 17 y Android SDK 34
  → `app/build/outputs/apk/release/app-release.apk` (requiere `keystore.properties`).
- **GitHub Actions** (`.github/workflows/build-apk.yml`): compila la APK **firmada** con la clave guardada en los
  *secrets* del repositorio (`KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD`) y comprueba que la
  firma es la de la app antes de publicar nada.
  - Cada push a `main` → APK de prueba en *Actions → ejecución → Artifacts* (no se publica).
  - Publicar una versión: sube `versionName` y `versionCode` (+1) en `app/build.gradle`, y crea la Release `vX.Y`
    (desde *Releases → Draft a new release*, etiqueta nueva `vX.Y`) o empuja la etiqueta `vX.Y`.
    En ~2 minutos la APK queda adjunta a la Release y la app avisa de la actualización.
    Si la etiqueta no coincide con `versionName`, no se publica.

## Para asistentes de IA que editen este repositorio
- El simulador está en `app/src/main/assets/index.html` (un único HTML; se puede probar en navegador).
- **No tocar** la firma de `app/build.gradle`, ni crear keystores, ni subir APKs, ni modificar el flujo de GitHub Actions.
- Para publicar una versión basta con subir `versionName`/`versionCode` y crear la Release; la APK la compila GitHub.
- **Antes de subir cambios, parte siempre de la última versión de `main`.** Nunca sustituyas `.github/workflows/`,
  `README.md` ni `app/build.gradle` por copias antiguas, y no añadas `gradlew` ni `gradle/wrapper/` (GitHub usa Gradle 8.7).
- La vista previa web es `npm run dev` (`server.js`, puerto 3000): inyecta un AndroidBridge simulado solo al servir la página.
