# Simulador ASIR — App Android (v2.0)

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
- **GitHub Actions:** el flujo actual compila la versión *debug* (firma distinta en cada ejecución; no sirve para actualizar
  encima de la release). Para firmar en GitHub habría que añadir la clave como *secret* del repositorio.
