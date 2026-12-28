# RPG Maker XP / VX / VX Ace con mkxp-z

Estos juegos usan scripts Ruby (RGSS) y necesitan un motor nativo. UnityPort usa **mkxp-z Reworked**
(paquete `com.hatkid.mkxpz`) como motor y puede trabajar de dos maneras.

## 1. APK propio (por defecto, experimental)
1. Detecta XP/VX/Ace por `Game.ini`, `Data/Scripts.*` o `Game.rgss*a`.
2. Toma el APK del motor (importado en **Plantillas → Importar APK de mkxp-z**, o el de la app instalada).
3. Edita su manifiesto binario (`AxmlEditor`) y `resources.arsc` (`ArscPatcher`): nuevo `package`, etiqueta,
   autoridades y permisos renombrados (las clases `com.hatkid.mkxpz.*` se conservan), y se sustituye la actividad
   de arranque por `RgssLauncherActivity`.
4. Añade el juego en `assets/game`, el RTP elegido en `assets/rtp` y un `unityport_rgss.json`.
5. Alinea y firma. En el primer arranque el lanzador copia el juego a `files/games/<id>` y el RTP a
   `files/RTP/<nombre>` (el motor busca el RTP en esa carpeta) y abre `com.hatkid.mkxpz.MainActivity`
   con `mkxpz.game_path`, `mkxpz.game_title` y `mkxpz.game_id`.

Límites: solo corre en las arquitecturas que traiga el APK del motor (el de arm64 no sirve en 32 bits);
el icono es el del motor; mkxp-z es GPLv2+, así que compartir el APK resultante exige cumplir esa licencia;
el RTP de RPG Maker tiene su propia licencia: úsalo solo para tu propio uso.

## 2. Preparación asistida
Con el interruptor apagado (o sin motor) la app copia el juego a `/storage/emulated/0/mkxp-z/<juego>/`, comprueba
`mkxp-z/RTP/<RTP>/` (leyendo `Game.ini`) y abre mkxp-z.

## Error `No such file or directory - Graphics/Titles2/...`
Es el RTP que falta. Carpeta esperada: `RTP/RPGVXAce` (VX Ace), `RTP/RPGVX` (VX) o `RTP/Standard` (XP), con
`Graphics` y `Audio` dentro. Elígela en **Plantillas → RTP** antes de crear el APK.
