# UnityPort Android

Reempaqueta builds de Unity en un APK firmado, directamente en el teléfono (API 24+; Unity en ARM64 y web también en 32 bits). También empaqueta juegos web (RPG Maker MV/MZ, TyranoScript, HTML5, NW.js), juegos de RPG Maker XP/VX/VX Ace con su propio motor incluido y novelas visuales de Ren'Py con una plantilla del motor.

> ⚠️ Úsalo solo con juegos de tu propiedad o con permiso del titular. Ver "Limitaciones".

## Flujo
```mermaid
flowchart TD
  A[Seleccionar juego: carpeta, ZIP o APK] --> B{¿Web? RPG Maker MV/MZ, Tyrano, HTML5, NW.js}
  B -->|Sí| W[WebView + assets/www + overlay]
  B -->|No| C{¿RPG Maker XP/VX/VX Ace?}
  C -->|Sí| R[APK propio: motor mkxp-z incluido + juego + RTP + lanzador]
  C -->|No| RN{¿Ren'Py? game/ con .rpyc o .rpa}
  RN -->|Sí| RP[APK propio: plantilla del motor Ren'Py + juego]
  RN -->|No| D{¿Es un APK de Unity?}
  D -->|Sí| P[Reempaquetar: overlay táctil + optimizar assets del juego]
  D -->|No| E[Analizar: globalgamemanagers / level0]
  E -->|Mono Assembly-CSharp.dll| F[Elegir plantilla Unity versión exacta]
  E -->|IL2CPP global-metadata.dat| X[Error: GameAssembly x64 no corre en ARM64]
  F --> G[Reducir imágenes sueltas PNG/JPEG según calidad]
  G --> H[Inyectar datos + overlay táctil + touch_layout.json]
  H --> I[aapt2 link: AndroidManifest]
  W --> J[zipalign -p 4]
  R --> J
  P --> J
  I --> J
  J --> K[apksig v1+v2+v3]
  K --> L[PackageInstaller]
```

## Requisitos previos
Los assets que la app necesita al crear APKs se preparan solos al compilar (tarea de Gradle `prepareBundledAssets`):
1. `android.jar` (plataforma 35) sale del Android SDK instalado.
2. `overlay/overlay.dex` se compila desde `overlay/` con `javac` + `d8` (build-tools 34).
3. **Motor mkxp-z Reworked** para RPG Maker XP/VX/VX Ace: se descarga de una release fijada (arm64-v8a y armeabi-v7a) y se verifica con SHA-256. Va dentro de la app (`assets/engine/`), así que los juegos RGSS **no dependen de que mkxp-z esté instalado**.
4. **Ren'Py**: no se incluye el motor porque va atado a la versión de cada juego. Se usa como plantilla el APK de un juego Ren'Py (importado en Plantillas → Ren'Py o una app Ren'Py instalada). El juego debe ser una distribución compilada (`.rpyc` o `.rpa`); ver `docs/RENPY.md`.

Para Unity Mono hace falta una plantilla de la MISMA versión de Unity. La app la consigue de una app Unity instalada en el teléfono, de un APK importado o de una URL HTTPS propia (Plantillas). No redistribuyas las plantillas de Unity (licencia).

## Limitaciones reales
- **IL2CPP de PC no es portable** (código nativo x86-64). Solo Mono (DLL gestionadas) o rebuild.
- Los **shaders** de PC no se convierten; ver `docs/ERRORS.md`.
- Las **texturas** no se convierten a ASTC/ETC2 (pendiente). Solo se reducen imágenes sueltas PNG/JPEG; ver `docs/ERRORS.md`. La calidad se baja sola si el teléfono tiene poca RAM o una GPU muy débil (`MemoryGuard` y `GpuProfile`).
- Las **APK generadas** aplican la misma optimización: guardan solo las librerías nativas de la arquitectura del teléfono y, al abrirse, vuelven a bajar la calidad si la GPU del teléfono que juega es débil (`GpuTier`).
- Los **ZIP** de juegos se leen con Commons Compress: aceptan Deflate64, BZip2 y otros métodos de 7-Zip.
- Antes de crear un APK se comprueba el espacio libre en el almacenamiento interno.
- Versiones de formato serializado distintas entre versiones de Unity: la plantilla debe coincidir exactamente.
- Juegos con `data.unity3d` (UnityFS) requieren extraer antes (AssetsTools.NET).
- **APKs divididos (splits)** no se soportan: elige un APK único.
- **RPG Maker XP/VX/VX Ace**: si el juego usa el RTP, elige la carpeta RTP en Plantillas antes de crear el APK. mkxp-z es GPLv2+/GPLv3: si compartes el APK resultante, cumple esa licencia. El APK copia el juego a su almacenamiento interno en el primer arranque.
- **Ren'Py**: necesita una plantilla de su motor (APK de un juego Ren'Py) de la misma versión `major.minor` que el juego. Solo se aceptan distribuciones con scripts compilados (`.rpyc`/`.rpa`). El icono es el de la plantilla y no se aplican las optimizaciones de Unity (calidad de imágenes ni perfiles de GPU). Ver `docs/RENPY.md`.
- No redistribuyas las plantillas de Unity (licencia).

## Compilar
Abre en Android Studio (Ladybug+) con NDK 27 → Run. Gradle descarga el motor mkxp-z con verificación SHA-256 y genera `android.jar` y `overlay/overlay.dex`. También puedes descargar los APK (debug y release) desde los artefactos del workflow de GitHub Actions o desde la release `latest`, que se actualiza con cada push a `main`. La release usa `v*` como etiqueta para publicar un APK release con contraseña propia: define los secretos `UNITYPORT_KEYSTORE_BASE64`, `UNITYPORT_KEYSTORE_PASSWORD`, `UNITYPORT_KEY_ALIAS` y `UNITYPORT_KEY_PASSWORD`; sin ellos se firma con la clave de depuración. El APK release activa R8 y reduce recursos.
