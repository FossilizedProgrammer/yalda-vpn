# Yalda VPN

Android VPN client named "Yalda VPN" (package `com.yalda.vpn`), built on the
[Concord](https://github.com/concord-net/concord) core. Languages: English (default), Persian, Russian, Spanish and Chinese, chosen in Settings.

[فارسی](README.fa.md) · [Русский](README.ru.md) · [Español](README.es.md) · [中文](README.zh.md)

## Features
- One-tap connect with automatic working-node selection. Before connecting, the app checks the profile age: a profile older than 6 hours is updated first, then the app connects.
- Profile URL list managed in Settings (add / remove). The app tries each URL in order; if one fails, it tries the next.
- Settings: language, VPN / proxy mode, kill switch, split tunneling (choose excluded apps), share on LAN, SOCKS5 and HTTP port selection, profile URLs.
- Support page with Monero QR code, address and copy button.
- Bundled geodata (`geoip.metadb`, `ASN.mmdb`, `GeoSite.dat`) so profiles apply without extra downloads.
- DNS override that resolves through the selected proxy (fake-ip mode).
- Internal YouTube / Facebook connectivity check (not shown in the UI) that validates the connection and triggers fallback to the next source.
- Foreground service with notification and a warm Yalda-night UI with a split-flap Connect board that keeps one fixed width and clicks as the flaps turn.
- After connecting, the app shows the public IP and its country.
- Settings warns when Android may stop the VPN for battery saving, and opens the system screen to exempt the app.
- The app checks GitHub releases for a newer version, downloads the APK that fits the phone and hands it to the installer.

## Releases
Every tag that starts with `v` builds the core and the app in GitHub Actions for `armeabi-v7a` and
`arm64-v8a`, then publishes `YaldaVPN-<version>-armeabi-v7a.apk`, `YaldaVPN-<version>-arm64-v8a.apk` and
`YaldaVPN-<version>-universal.apk` on the release. Release APKs are signed with `app/yalda-release.jks`, so a
new version installs over the old one.

## Desktop app (Linux and Windows)

The desktop version is a native window that runs the Concord core inside one standalone executable. It works as a
local SOCKS5/HTTP proxy, or with VPN mode on it opens a TUN device in the same process and routes all traffic through
the selected node. VPN mode needs root on Linux or Administrator on Windows; proxy-only mode needs neither. It keeps
the phone app's flow: profile URLs and 6-hour profile refresh, geodata, DNS through the chosen proxy, automatic
working-node selection, public IP display, five languages, skip node / skip profile, logs and settings.

Build the single executable with Rust 1.97+:

```
scripts/build-desktop.sh
```

On Windows (PowerShell):

```
scripts\build-desktop.ps1
```

Output: `out/YaldaVPN-<version>-desktop-linux-<arch>` or `out/YaldaVPN-<version>-desktop-windows-<arch>.exe`.
The binary embeds the core, geodata, background image and UI icons, so copy that one file to use it. The app stores
its settings and profile in `~/.config/yalda` (`%USERPROFILE%\.config\yalda` on Windows). Linux needs the usual
desktop graphics libraries (X11 or Wayland and OpenGL), which every desktop already has. Run it with
`scripts/run-desktop.sh` / `scripts/run-desktop.ps1`.


## Layout
- `native-jni/`: Rust JNI glue (`libcore_jni.so`) exposing Concord's C ABI to Java.
- `core/concord/`: the Concord source the Android library is built from in CI.
- `app/src/main/jniLibs/armeabi-v7a/`: prebuilt `libconcord.so` and `libcore_jni.so` for local builds.
- `app/src/main/java/com/yalda/vpn/`:
  - `CoreClient.java`: JSON-RPC client over the Concord session callback.
  - `YaldaVpnService.java`: VPN service, core lifecycle, node selection, DNS/profile preparation.
  - `MainActivity.java`: home UI and connect flow.
  - `SettingsActivity.java`, `SplitTunnelActivity.java`, `DonateActivity.java`: settings, app exclusion picker and support page.
  - `Settings.java`, `Lang.java`: stored choices and in-app language handling.
  - `YamlFetcher.java`, `NetworkCheck.java`: profile download and connectivity probes.
  - `Mobile.java`, `FrameReceiver.java`, `PlatformHost.java`: classes matched by JNI bindings.
- `app/src/main/assets/geo/`: bundled geodata copied to the app files dir on first connect.
- `app/src/main/assets/default_profile.yaml`: fallback profile.

## Building the release APKs
One script builds the core, the JNI glue and the three APKs:

```
scripts/build-release-apks.sh
```

It needs `cargo` with `cargo-ndk` (`cargo install cargo-ndk`), the Android NDK, `ANDROID_HOME` and
Gradle 8.9+ in `PATH` (or `GRADLE` pointing at it). Output: `out/YaldaVPN-<version>-<abi>.apk`.

## Building the debug app
Requires Gradle 8.9+ and `ANDROID_HOME` set to an Android SDK with API 35 platform and build tools:

```
ANDROID_HOME=~/android-sdk gradle assembleDebug
```

APK output: `app/build/outputs/apk/debug/app-debug.apk`.

## Building the native libraries by hand
Build `libconcord.so` for Android with the NDK, then build `native-jni` against it:

```
cd core/concord && cargo ndk -t armv7-linux-androideabi --platform 24 -o ../../native-libs build --release -p concord-android
cd native-jni && CONCORD_LIB_DIR=$PWD/../native-libs/armeabi-v7a cargo ndk -t armv7-linux-androideabi --platform 24 -o ../app/src/main/jniLibs build --release
```
