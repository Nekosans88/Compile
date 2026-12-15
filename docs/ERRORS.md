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
- `MemoryGuard.recommend()` baja calidad automáticamente (<4 GB → LOW).
- Texturas: ASTC 8x8 (2 bpp) en LOW, 6x6 (3.56 bpp) MEDIUM; limitar a `maxTexSize` y generar mips.
- Procesar texturas en streaming (una a la vez) y liberar buffers; nunca cargar `resources.assets` completo (usar `FileChannel.map` por rangos).
- `android:largeHeap="true"` solo para la app de port; el juego resultante: activar `Texture Streaming` y `Quality: Low`.
- Capturar `onTrimMemory` en el overlay y reducir calidad en caliente.

## 3. Fallos de ejecución de binarios
- `Permission denied` al ejecutar aapt2: el binario debe ir como `lib*.so` en `jniLibs/arm64-v8a` + `useLegacyPackaging = true`.
- `INSTALL_FAILED_...`: revisar alineación 4 KB (zipalign -p) y que los .so estén STORED.
- Android 15: compilar tus .so con `max-page-size=16384`.
