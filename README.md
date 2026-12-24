# Astream

Primera versión de Astream, una app Android para transmitir la pantalla o un juego del teléfono a Twitch, YouTube o X, y para mandar esa pantalla a una PC.

La interfaz está en español.

## Qué hace esta versión

- Captura la pantalla con MediaProjection y codifica video H.264 y audio AAC.
- Publica por RTMP o RTMPS con la URL de ingesta y una clave que escribe el usuario. No hay claves en el repositorio.
- Destinos: Twitch, YouTube, X (URL y clave pegadas a mano), RTMP propio y PC/OBS.
- Audio: solo audio del dispositivo, audio del dispositivo más micrófono, o sin audio.
- Cámara frontal o trasera como fuente de video, y vista previa flotante de la cámara mientras se transmite la pantalla.
- Servicio en primer plano para la captura y la transmisión.
- `minSdk` 29, porque el audio del dispositivo usa `AudioPlaybackCapture`.

## PC, OBS y scrcpy

Para OBS, el teléfono publica a un servidor RTMP en la PC. En la app están los pasos: MediaMTX u otro servidor en el puerto 1935, fuente de medios en OBS, y la opción de `adb reverse` por USB.

scrcpy refleja cualquier Android por USB o Wi‑Fi. No necesita Astream ni un protocolo propio. En OBS se captura la ventana de scrcpy.

## Compilar

Hace falta JDK 17 o posterior y el SDK de Android 36.

```bash
./gradlew assembleDebug
```

El APK queda en `app/build/outputs/apk/debug/app-debug.apk`.

## Qué falta probar en un teléfono

Esta versión compila, pero la captura real, el audio del juego, la cámara, el permiso de superposición y la publicación a Twitch, YouTube, X u OBS solo se pueden comprobar en un dispositivo físico con Android 10 o posterior.
