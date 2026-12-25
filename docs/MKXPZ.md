# RPG Maker XP / VX / VX Ace (RGSS)

UnityPort reconoce estos juegos por `Game.ini`, `Data/Scripts.*` o `Game.rgss*a`. No necesita que la app mkxp-z esté
instalada: el motor **mkxp-z Reworked** va incluido en UnityPort (`assets/engine/`, arm64-v8a y armeabi-v7a, release
1.0.2 verificada con SHA-256) y cada juego se empaqueta en su propio APK autocontenido.

## Qué hace al crear el APK
1. Toma el APK del motor incluido en la app (`assets/engine/mkxpz-<abi>.apk`) y lo extrae a su carpeta interna
   la primera vez. No hay que instalar ni importar nada.
2. Edita su manifiesto binario (`AxmlEditor`) y `resources.arsc` (`ArscPatcher`): nuevo `package`, etiqueta, autoridades y
   permisos renombrados (las clases `com.hatkid.mkxpz.*` se conservan), y se sustituye la actividad de arranque por
   `RgssLauncherActivity`.
3. Añade el juego en `assets/game`, el RTP elegido en `assets/rtp` y un `unityport_rgss.json`.
4. Alinea y firma. En el primer arranque el lanzador copia el juego a `files/games/<id>` y el RTP a `files/RTP/<nombre>`
   (el motor busca el RTP en esa carpeta) y abre `com.hatkid.mkxpz.MainActivity` con `mkxpz.game_path`,
   `mkxpz.game_title` y `mkxpz.game_id`.

La versión guardada en `unityport_rgss.json` es un hash SHA-256 del contenido del juego y del RTP: volver a crear el APK
con los mismos archivos no hace que el lanzador los copie otra vez. Las partidas guardadas (`Save*`) no se sobrescriben.

## RTP
`Game.ini` declara el RTP (`RTP=` en VX / VX Ace, `RTP1=` en XP). Sin `Game.ini` se deduce por las extensiones
(`.rvdata2`/`.rgss3a` → `RPGVXAce`, `.rvdata`/`.rgss2a` → `RPGVX`, `.rxdata`/`.rgssad` → `Standard`).
Si el RTP no está elegido en **Plantillas → Elegir carpeta RTP**, el APK se crea sin él y se avisa: el juego fallará con
errores como `No such file or directory - Graphics/Titles2/...`.

## Límites
- Cada APK resultante solo trae el motor de la arquitectura del teléfono que lo creó (`arm64-v8a` o `armeabi-v7a`).
- El icono es el del motor; el APK pesa ~15 MB más el juego (y el RTP si se incluye).
- El primer arranque copia el juego a `files/games/<id>`, así que el juego ocupa espacio dos veces (APK + copia interna).
- mkxp-z es GPLv2+/GPLv3: si compartes el APK resultante debes cumplir esa licencia y ofrecer el código fuente.
- El RTP de RPG Maker tiene su propia licencia: úsalo solo para tu propio uso.
- UnityPort ya no abre ni instala la app mkxp-z: todo el juego va dentro de su propio APK.
