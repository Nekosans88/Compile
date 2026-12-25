# Errores críticos y soluciones

## 1. Shaders DirectX → OpenGL ES 3.2 / Vulkan
Los shaders en un build de PC están compilados a DXBC/DXIL dentro de `resources.assets`/`sharedassets*`.
**No existe conversión fiable on-device** (el bytecode ya no contiene las variantes GLSL/SPIR-V).
Opciones reales:
- **Rebuild desde el proyecto Unity** con Android como target (única vía 100% fiable).
- Si el juego usa solo shaders Standard/Unlit/Sprites: reemplazar los Shader objects por los de la
  plantilla Android (`Hidden/InternalErrorShader`, `Standard`, `Sprites/Default`) mediante tabla de mapeo por nombre.
- Shaders custom: fallback a `Mobile/Diffuse` + log de materiales afectados (magenta = shader roto).
- Forzar `GraphicsAPI`: GLES3 por defecto; Vulkan solo en API ≥ 29 con driver confiable. Añadir
  `-force-gles` / `-force-vulkan` como intent extra en el launcher de la plantilla.

## 2. Memoria en gama media
- `MemoryGuard.recommend()` usa `isLowRamDevice` y baja a LOW automáticamente (<4 GB).
- LOW real: imágenes sueltas PNG/JPEG a 1024 px (JPEG 75), escala de render Unity 0.75, WebView ligero con renderizador canvas y límite de 30 FPS.
- **Texturas ASTC/ETC2: no implementado.** `ImageOptimizer` solo reduce imágenes sueltas PNG/JPEG (por ejemplo en
  `assets/bin/Data` o en APKs de Unity). Las texturas dentro de `resources.assets`/`sharedassets*` no se tocan porque
  haría falta parsear el SerializedFile y comprimir con `astcenc` (no incluido). La calidad LOW/MEDIUM reduce tamaño y RAM
  de esas imágenes y la resolución de render; no convierte texturas a ASTC.
- Procesar texturas en streaming (una a la vez) y liberar buffers; nunca cargar `resources.assets` completo (usar `FileChannel.map` por rangos).
- El overlay captura `onTrimMemory` y baja la resolución de render en caliente; el visor web libera caché y memoria.

## 3. Fallos de ejecución de binarios
- `Permission denied` al ejecutar aapt2: el binario debe ir como `lib*.so` en `jniLibs/arm64-v8a` + `useLegacyPackaging = true`.
- `INSTALL_FAILED_...`: revisar alineación 4 KB (zipalign -p) y que los .so estén STORED.
- Android 15: compilar tus .so con `max-page-size=16384`.
- Sin `aapt2`/`zipalign` para la ABI (32 bits): los juegos web usan un manifiesto AXML propio y no necesitan esos
  binarios; los juegos de Unity y RGSS sí los necesitan.
