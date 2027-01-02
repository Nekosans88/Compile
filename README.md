# UnityPort Android

Reempaqueta builds de Unity en un APK firmado, directamente en el teléfono (API 24+; Unity en ARM64 y web también en 32 bits).

> ⚠️ Úsalo solo con juegos de tu propiedad o con permiso del titular. Ver "Limitaciones".

## Flujo
```mermaid
flowchart TD
  A[Seleccionar carpeta o archivo - SAF] --> Z[EngineDetector: nombres y firmas de todos los motores]
  Z -->|Unity| B[Analizar: globalgamemanagers / level0]
  B --> C{Mono o IL2CPP?}
  C -->|Mono Assembly-CSharp.dll| D[Elegir plantilla Unity versión exacta]
  C -->|IL2CPP global-metadata.dat| E{Build de PC?}
  E -->|Sí| X[Error: GameAssembly x64 no corre en ARM64]
  E -->|Android| D
  Z -->|Web: HTML5, RPG Maker MV/MZ, TyranoScript| WEB[WebGameBuilder: WebView + assets/www]
  Z -->|Ren'Py| R[RenpyApkBuilder + plantilla base del motor]
  Z -->|RPG Maker XP/VX/VX Ace| RG[RgssApkBuilder + mkxp-z]
  Z -->|WOLF RPG| W[EasyWolf o Wolfrium]
  Z -->|GameMaker 8.0/8.1/8.2| GM8[GameMakerApkBuilder + plantilla gm8runner]
  Z -->|GameMaker: Studio / 2 (data.win)| GMS[GmStudioApkBuilder + plantilla gmrunner]
  Z -->|ENIGMA, Godot, RPG Maker 2000/2003, Kirikiri, Flash| X2[Error claro: motor detectado no soportado]
  D --> F[Mejorar texturas sueltas (PNG/JPEG/WebP) según la calidad]
  F --> G[Inyectar datos + overlay táctil + touch_layout.json]
  G --> H[aapt2 link: AndroidManifest]
  H --> I[zipalign -p 4]
  I --> J[apksig v1+v2+v3]
  J --> K[PackageInstaller]
```

## Requisitos previos
1. Binarios ARM64 de `aapt2` y `zipalign` (de Android SDK build-tools compilados para ARM64/Termux) → `app/src/main/jniLibs/arm64-v8a/libaapt2.so` y `libzipalign.so`.
2. `android.jar` (plataforma 34) → `app/src/main/assets/android.jar`.
3. Plantillas Unity: copia desde TU instalación de Unity (`PlaybackEngines/AndroidPlayer/Variations/<mono|il2cpp>/Release/Player`) comprimidas como `templates/<versión>-<mono|il2cpp>.zip`.
4. Overlay (dex + .so) en `assets/overlay/` (no incluido).
5. Para ASTC: añade astcenc en `cpp/third_party/`.

## Limitaciones reales
- **IL2CPP de PC no es portable** (código nativo x86-64). Solo Mono (DLL gestionadas) o rebuild.
- Los **shaders** de PC no se convierten; ver `docs/ERRORS.md`.
- Versiones de formato serializado distintas entre versiones de Unity: la plantilla debe coincidir exactamente.
- Juegos con `data.unity3d` (UnityFS) requieren extraer antes (AssetsTools.NET).
- No redistribuyas las plantillas de Unity (licencia).

## Compilar
Abre en Android Studio (Ladybug+) con NDK 27 → Run.
