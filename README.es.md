# Yalda VPN

Cliente VPN para Android llamado «Yalda VPN» (paquete `com.yalda.vpn`), basado en el núcleo
[Concord](https://github.com/concord-net/concord). Idiomas: inglés (por defecto), persa, ruso, español y
chino, elegidos en Ajustes.

[English](README.md) · [فارسی](README.fa.md) · [Русский](README.ru.md) · [中文](README.zh.md)

## Funciones
- Conexión con un toque y elección automática de un nodo que funcione. Antes de conectar se mira la edad del perfil: un perfil de más de 6 horas se actualiza primero y luego se conecta.
- Lista de direcciones de perfil en Ajustes (añadir y quitar). La app prueba cada dirección en orden; si una falla, pasa a la siguiente.
- Ajustes: idioma, modo VPN o proxy, kill switch, túnel dividido (elegir apps excluidas), compartir en la red local, puertos SOCKS5 y HTTP, direcciones de perfil.
- Página de apoyo con código QR de Monero, dirección y botón de copiar.
- Geodatos incluidos (`geoip.metadb`, `ASN.mmdb`, `GeoSite.dat`) para aplicar perfiles sin descargas extra.
- DNS propio que resuelve a través del proxy elegido (modo fake-ip).
- Comprobación interna de YouTube y Facebook (no se ve en la interfaz) que valida la conexión y pasa a la siguiente fuente si falla.
- Servicio en primer plano con notificación y un aspecto cálido de noche de Yalda, con un panel de solapas que mantiene el ancho y suena al girar las letras.
- Después de conectar, la app muestra la IP pública y su país.
- Ajustes avisa cuando Android puede detener la VPN para ahorrar batería y abre la pantalla del sistema.
- La app consulta las versiones de GitHub, descarga el APK que corresponde al teléfono y lo pasa al instalador.

## Versiones
Cada etiqueta que empieza por `v` compila el núcleo y la app en GitHub Actions para `armeabi-v7a` y
`arm64-v8a`, y publica `YaldaVPN-<version>-armeabi-v7a.apk`, `YaldaVPN-<version>-arm64-v8a.apk` y
`YaldaVPN-<version>-universal.apk` en la versión. Los APK se firman con `app/yalda-release.jks`, así que una
versión nueva se instala sobre la anterior.

## Estructura
- `native-jni/`: puente JNI en Rust (`libcore_jni.so`) que expone el C ABI de Concord a Java.
- `core/concord/`: el código de Concord con el que la CI compila la biblioteca de Android.
- `app/src/main/jniLibs/armeabi-v7a/`: `libconcord.so` y `libcore_jni.so` ya compilados para builds locales.
- `app/src/main/java/com/yalda/vpn/`:
  - `CoreClient.java`: cliente JSON-RPC sobre la sesión de Concord.
  - `YaldaVpnService.java`: servicio VPN, ciclo del núcleo, elección de nodo, preparación de DNS y perfil.
  - `MainActivity.java`: pantalla principal y flujo de conexión.
  - `SettingsActivity.java`, `SplitTunnelActivity.java`, `DonateActivity.java`: ajustes, selector de apps excluidas y página de apoyo.
  - `Settings.java`, `Lang.java`: ajustes guardados e idioma dentro de la app.
  - `YamlFetcher.java`, `NetworkCheck.java`: descarga del perfil y pruebas de conexión.
  - `Mobile.java`, `FrameReceiver.java`, `PlatformHost.java`: clases a las que llama JNI.
- `app/src/main/assets/geo/`: geodatos que se copian a la carpeta de la app en la primera conexión.
- `app/src/main/assets/default_profile.yaml`: perfil de reserva.

## Compilar los APK de versión
El script compila los tres archivos:

```
scripts/build-release-apks.sh
```

Necesita `cargo` con `cargo-ndk` (`cargo install cargo-ndk`), el NDK de Android, `ANDROID_HOME` y Gradle 8.9+.
Salida: `out/YaldaVPN-<version>-<abi>.apk`.

## Compilar la versión de prueba
```
ANDROID_HOME=~/android-sdk gradle assembleDebug
```

Salida: `app/build/outputs/apk/debug/app-debug.apk`.
