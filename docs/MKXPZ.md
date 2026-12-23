# RPG Maker XP / VX / VX Ace (modo mkxp-z asistido)

Estos juegos usan scripts Ruby (RGSS) y necesitan un motor nativo. UnityPort no genera un APK para ellos:
prepara el juego para el reproductor **mkxp-z** (paquete `com.hatkid.mkxpz`).

## Qué hace la app
1. Detecta XP/VX/Ace por `Game.ini`, `Data/Scripts.*` o `Game.rgss*a`.
2. Copia el juego a `/storage/emulated/0/mkxp-z/<nombre>/` (carpeta o ZIP).
3. Lee `Game.ini` (`RTP=` / `RTP1=`) y comprueba `/storage/emulated/0/mkxp-z/RTP/<RTP>/`.
4. Si falta el RTP y elegiste una carpeta en **Plantillas → RTP**, la copia sola.
5. Muestra el resultado y el botón **Abrir mkxp-z**.

## Error `No such file or directory - Graphics/Titles2/...`
Es el RTP que falta (recursos estándar de RPG Maker). Carpeta esperada:
`mkxp-z/RTP/RPGVXAce` (VX Ace), `mkxp-z/RTP/RPGVX` (VX) o `mkxp-z/RTP/Standard` (XP),
con `Graphics` y `Audio` dentro.

## Por qué no hay APK propio
La pantalla de juego de mkxp-z no es accesible desde otras apps, y un APK propio exigiría cambiar el nombre del
paquete y cumplir la GPLv2+. Se puede estudiar más adelante.
