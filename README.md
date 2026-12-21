# Yalda VPN

Android VPN client named "Yalda VPN" (package `com.yalda.vpn`), built on the
[Concord](https://github.com/concord-net/concord) core. Languages: English (default), Persian, Russian, Spanish and Chinese, chosen in Settings.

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

## Building the native libraries
Build `libconcord.so` from the Concord repository for Android (`bins/android`) with the Android NDK:

```
cargo build --release --target armv7-linux-androideabi -p concord-android
```

Copy it to `app/src/main/jniLibs/armeabi-v7a/libconcord.so`. Build `native-jni` the same way and copy
`libcore_jni.so` next to it. The CI workflow does the same for `arm64-v8a` with `cargo ndk`.

## Building the app
Requires Gradle 8.9+ and `ANDROID_HOME` set to an Android SDK with API 33+ platform and build tools:

```
ANDROID_HOME=~/android-sdk ./gradlew assembleDebug
```

APK output: `app/build/outputs/apk/debug/app-debug.apk`.
