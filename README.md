# DavidLG IPTV Player — Android / Android TV

Versión 4.3.0-native · Kotlin + Jetpack Compose + Media3

## Base de esta versión
- Conserva las experiencias Clásica y OTT de la base nativa `lgiptv-main`.
- Ajustes compartidos para listas, reproductor, audio, vídeo avanzado, red/búfer, EPG, apariencia y catálogo VOD.
- Inicio de sesión y registro de cuenta DAVIDLG conectado a la API PHP del panel.
- Activación de dispositivo mediante código y vinculación QR con otro dispositivo autorizado.
- Catálogos del panel cargados desde la API; la aplicación no accede directamente a SQLite.
- Fuentes locales M3U/Xtream y EPG XMLTV conservadas.
- Reproductor Media3/ExoPlayer con HLS, DASH/MPD, ClearKey y Widevine según soporte del dispositivo y autorización de la fuente.
- La pantalla permanece activa mientras el reproductor está abierto y se libera al salir.

## Compilar
En Android Studio: **Build → Build APK(s)**. También se incluye el workflow de GitHub Actions.

## Nota de verificación
La integración de esta actualización está en desarrollo y debe pasar una compilación completa y pruebas en dispositivo antes de considerarse versión final. La compatibilidad DRM depende de la fuente, licencia, navegador/dispositivo y capacidades de Media3.
