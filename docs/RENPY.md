# Ren'Py (novelas visuales)

UnityPort reconoce juegos de **Ren'Py** (carpeta o ZIP con `game/` y scripts `.rpyc`, o archivos `.rpa`) y crea un
APK propio. Ren'Py no tiene un motor único: cada juego va atado a la versión de Ren'Py con la que se
compiló. Por eso el APK se arma con una **plantilla del motor**: el APK de un juego Ren'Py.

## Qué hace al crear el APK
1. Busca la carpeta `game/` del juego (hasta 4 niveles) y lee `game/script_version.txt` para saber su versión de
   Ren'Py (por ejemplo `(8, 6, 2)` → `8.6.2`).
2. Busca una plantilla compatible: una guardada en **Plantillas → Ren'Py** o, si activaste la opción, una app
   Ren'Py instalada en el teléfono. Si no hay, avisa y no crea nada.
3. Copia de la plantilla el motor (`lib/<abi>/librenpython.so`, `classes*.dex`, `assets/private.mp3` y
   `assets/x-renpy/x-common`), cambia el paquete en el manifiesto y en `resources.arsc`, y pone el nombre elegido.
4. Copia el juego a `assets/x-game/...`. Ren'Py espera cada segmento con el prefijo `x-`
   (por ejemplo `game/images/bg.png` → `assets/x-game/x-images/x-bg.png`). Los `.rpa` se
   descomprimen y su contenido se copia como archivos sueltos: Ren'Py para Android no lee los
   `.rpa` que están dentro del APK (solo lee archivos sueltos).
5. Deja solo las librerías nativas de la arquitectura del teléfono, alinea y firma.

El primer arranque lo hace el propio motor: extrae su parte interna (`private.mp3`) a la carpeta privada y lee el
juego directamente del APK. No hace falta instalar otra app ni copiar el juego aparte.

## Plantilla
- Sirve **cualquier APK de un juego Ren'Py**: impórtalo en Plantillas → Ren'Py, o instala el juego y usa
  "Buscar apps Ren'Py instaladas".
- Debe ser de la **misma versión de Ren'Py** que el juego (mismo `major.minor`). Si solo hay una del mismo `major`,
  se usa y se avisa; el juego puede fallar al abrir.
- La plantilla se guarda en la carpeta privada de UnityPort (`files/renpy_templates`). Ocupa lo que el motor:
  unos 40 MB por arquitectura más el motor Python.

## Requisitos del juego
- Debe ser una **distribución compilada** (la que se hace con "Build Distributions" en Ren'Py): `game/` con
  `.rpyc` o `.rpa`. Los proyectos con solo `.rpy` no se pueden compilar en el teléfono y se rechazan con un aviso.
- Los archivos `.rpy` de la distribución no se copian (Ren'Py no puede escribir `.rpyc` dentro del APK).
- Los `.rpa` se descomprimen al crear el APK (RPA-3.0, RPA-2.0 y RPA-1.0); su contenido se copia
  como archivos sueltos. Los medios y `.rpyc` se guardan sin comprimir en el APK para que el motor
  los lea rápido.

## Límites
- El APK usa el icono que elijas en la app (reemplaza el de la plantilla). Si no eliges uno, conserva el icono de la plantilla; en la base es el icono de Ren'Py.
- No se reduce la calidad de las imágenes ni se aplican los perfiles de GPU: Ren'Py trae su propio escalado y sus
  opciones. Los ajustes de calidad de UnityPort no se usan en este modo.
- El APK pesa el motor de la plantilla + el juego. Con una plantilla de juego normal suele quedar en 50–70 MB más
  los datos del juego.
- Las fuentes (`.ttf`, `.otf`, etc.) que el juego trae en su carpeta raíz, junto a `game/`, también se copian al APK como si estuvieran en `game/`. Algunos juegos dejan ahí sus fuentes y en PC usan la fuente instalada en el sistema; así el APK usa la fuente del propio juego.
- Las partidas guardadas se guardan en la carpeta privada del APK nuevo, no en la del juego original.
- Ren'Py es software libre (licencia MIT). Los recursos del juego y su historia tienen sus propios derechos:
  usa el APK solo con juegos de tu propiedad o con permiso.

## Plantilla base (sin juego)
Si no tienes un juego Ren'Py que sirva de plantilla, UnityPort puede descargar una plantilla base del motor
desde la release `renpy-base` del repositorio. La base que se usa depende de la versión del juego:
Ren'Py 8.5.3 (39 MB) para juegos 8.0 a 8.5, Ren'Py 8.6.2 (43 MB) para juegos 8.6 o más y Ren'Py 7.8.4 (27 MB)
para juegos 7.x. Las tres traen `arm64-v8a` y `armeabi-v7a` (sin `x86_64`).
La descarga automática se activa en Plantillas → Ren'Py → "Descargar automáticamente si falta". El botón
"Descargar plantilla Ren'Py (base)" descarga la base 8.5.3; las otras se descargan solas cuando se necesitan.
Si la descarga falla, el error muestra el motivo. Para generar las bases tú mismo, ejecuta el workflow
`Build RenPy Base APK` en GitHub Actions (entrada `renpy_version`: 8.5.3, 8.6.2 o 7.8.4).

Los juegos 8.0 a 8.5 usan la base 8.5.3 y no la 8.6.2: la 8.6 cambió a SDL3 y a funciones nuevas, y los
juegos viejos pueden cerrarse al abrir con ella. La base 8.6.2 se reserva para juegos hechos con 8.6.
