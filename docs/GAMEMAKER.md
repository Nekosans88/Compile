# GameMaker 8.0 / 8.1 / 8.2 (gm8runner)

## Detección
`EngineDetector` reconoce los juegos de GameMaker 8 por:
- Firmas binarias en el `.exe`: magic `1234321` seguido de la versión `800`/`810`/`820`, o la firma fija de GM 8.1 (`E8 80 F2 DD FF C7 45 F0`). El escaneo empieza al final de las secciones PE y lee como máximo 32 MB.
- Archivos fuente `.gmk`, `.gm81`, `.gm82`.
- GameMaker: Studio (`data.win`/`game.droid` con cabecera `FORM`) y ENIGMA (`.egm`) se detectan, pero todavía no se pueden convertir.

## Motor
Los APK se crean con **gm8runner** (MIT, https://github.com/Player124413/gm8runner), un runtime nativo de GameMaker 8 para Android (SDL3 + OpenGL ES 3.0). Trae `libgm8runner.so` y `libSDL3.so` para ARM64 y ARM 32 bits, carga el `.exe` de GM 8 directamente y tiene mando táctil editable.

## Flujo
1. `PortWorker` detecta el motor y llama a `GameMakerApkBuilder`.
2. `Gm8Prep` busca el `.exe` real de GameMaker 8 (por firma) en la carpeta o ZIP y usa su carpeta como raíz del juego.
3. `Gm8TemplateStore` obtiene la plantilla: APK importado → app `dev.gm8runner` instalada → descarga automática de la release `android-native-latest`.
4. `GameMakerApkBuilder` cambia el paquete, el nombre y el icono de la plantilla, agrega `Gm8LauncherActivity` (overlay), copia **todos** los archivos del juego a `assets/game` y guarda `assets/unityport_gm8.json`.
5. En el primer arranque, `Gm8LauncherActivity` extrae `assets/game` a la carpeta privada y abre `dev.gm8runner.GameActivity` con la carpeta del juego, las partidas y el mando táctil.

## Límites
- Solo `.exe` de GM 8 (los `.gmk`/`.gm81` son proyectos fuente: hay que exportarlos como `.exe` desde GameMaker 8).
- Los juegos que dependen de DLL de Windows pueden fallar; gm8runner trae algunos reemplazos (gm82*, GMFMODSimple, SuperSound, etc.).
- La plantilla descargada se guarda en `files/gm8_templates/gm8runner-base.apk`.
