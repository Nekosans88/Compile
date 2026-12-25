# WOLF RPG Editor (Woditor)

## Detección (ya incluida)
La app reconoce un juego de WOLF RPG por `Data.wolf`, `Data/BasicData/Game.dat`,
`Data/BasicData/CommonEvent.dat` o archivos `.mps` en `Data/MapData/`, y avisa con el nombre del motor.

## Motor
No hay forma de ejecutar estos juegos con un visor web. Existe **Wolfrium**
(https://github.com/JeremyDaaxel/wolfrium), un reproductor nativo para Android (WOLF 1 y 2 con buen soporte,
WOLF 3 en desarrollo, archivos `.wolf` cifrados y nombres japoneses, mando táctil propio).

## Siguiente paso para generar un APK por juego
Igual que con mkxp-z: usar su APK como plantilla. Hace falta analizar ese APK (actividades, extras del intent que
reciben la carpeta del juego, dónde guarda partidas, licencia) antes de escribir el constructor. No se portará
a mano el descifrado de `.wolf` (WolfDec/UberWolf) a JNI: Wolfrium ya lo trae, y una implementación sin motor
detrás no permitiría jugar.
