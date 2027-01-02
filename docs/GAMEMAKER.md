# GameMaker (GameMaker 8 y GameMaker: Studio / 2)

## Detección
`EngineDetector` reconoce los juegos de GameMaker por:
- **GameMaker 8.0 / 8.1 / 8.2**: firmas binarias en el `.exe` (magic `1234321` seguido de la versión `800`/`810`/`820`, o la firma fija de GM 8.1 `E8 80 F2 DD FF C7 45 F0`). El escaneo empieza al final de las secciones PE y lee como máximo 32 MB. También reconoce proyectos fuente `.gmk`, `.gm81`, `.gm82`.
- **GameMaker: Studio / 2**: archivos `data.win`, `game.droid`, `game.unx` o `game.ios` con cabecera `FORM` (WAD de GameMaker: Studio 1.4 y GameMaker 2 / 2.3+).
- ENIGMA (`.egm`) se detecta, pero todavía no se puede convertir.

## Motor
- **GameMaker 8**: **gm8runner** (MIT, https://github.com/Player124413/gm8runner), runtime nativo (SDL3 + OpenGL ES 3.0) con `libgm8runner.so` y `libSDL3.so`. Carga el `.exe` de GM 8 directamente.
- **GameMaker: Studio / 2**: **gmrunner** (GPL-3.0, https://github.com/KliffDesaix/gmrunner), runtime nativo (SDL2 + OpenGL ES) con `libmain.so` y `libSDL2.so` (solo ARM64 por ahora). Lee `data.win` y ejecuta su bytecode; no soporta juegos YYC (código nativo). Si compartes el APK creado, debes cumplir la licencia GPL-3.0 del motor.

## Flujo
1. `PortWorker` detecta el motor y llama a `GameMakerApkBuilder` (GM 8) o a `GmStudioApkBuilder` (Studio / 2).
2. `Gm8Prep` busca el `.exe` real de GM 8 por firma y usa su carpeta como raíz del juego. `GmStudioPrep` busca `data.win` (o `game.unx`/`game.droid`) con cabecera `FORM` y usa su carpeta como raíz.
3. `Gm8TemplateStore` / `GmStudioTemplateStore` obtienen la plantilla: APK importado → app del motor instalada → descarga automática de la release.
4. El empaquetador cambia el paquete, el nombre y el icono de la plantilla, agrega su lanzador (overlay), copia **todos** los archivos del juego a `assets/game` y guarda sus metadatos.
5. En el primer arranque, el lanzador extrae `assets/game` a la carpeta privada y abre la actividad del motor con la carpeta del juego.

## Interfaz de los juegos GameMaker
- **GameMaker 8**: UnityPort convierte sus botones (preset o los movidos en la app) al archivo de mando de gm8runner (`GMTOUCH1`, `assets/unityport_gm8_layout.cfg`). En el primer arranque se copia a `files/layouts/<id>.cfg`; si el jugador lo cambia con la píldora de edición de gm8runner, se respeta en los siguientes arranques. Los botones de dirección se agrupan en una cruceta.
- **GameMaker: Studio / 2**: el lanzador escribe el nombre y el icono elegidos en el `gmrunner.ini` del juego (`title`, `icon` + `gmrunner-icon.png`) sin pisar cambios del jugador. El juego usa los controles táctiles automáticos de gmrunner (solo los botones que el juego usa) y su menú Material (Reanudar, Controles, Salir), con botón flotante o gestos de tres dedos.
- Pantalla de carga de ambos: icono elegido, nombre, barra de progreso y porcentaje de archivos copiados.

## Texturas
Las imágenes sueltas del juego (PNG, JPEG, WebP) se recomprimen con la calidad gráfica elegida **sin cambiar su tamaño**: los sprites y tilesets de GameMaker usan sus píxeles originales.

## Límites
- GM 8: los `.gmk`/`.gm81` son proyectos fuente: hay que exportarlos como `.exe` desde GameMaker 8.
- Studio / 2: juegos YYC, GMRT o anteriores a Studio 1.0.198 (sin bytecode) no arrancan; el motor avisa. Extensiones nativas (DLL) devuelven 0 salvo FMOD.
- Los juegos que dependen de DLL de Windows pueden fallar; gm8runner trae algunos reemplazos (gm82*, GMFMODSimple, SuperSound, etc.).
- La plantilla descargada se guarda en `files/gm8_templates/gm8runner-base.apk` o `files/gmstudio_templates/gmrunner-base.apk`.
