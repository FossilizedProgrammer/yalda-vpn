# Yalda VPN

Android-клиент VPN «Yalda VPN» (пакет `com.yalda.vpn`) на ядре
[Concord](https://github.com/concord-net/concord). Языки: английский (по умолчанию), персидский, русский,
испанский и китайский — выбираются в настройках.

[English](README.md) · [فارسی](README.fa.md) · [Español](README.es.md) · [中文](README.zh.md)

## Возможности
- Подключение одним касанием с автоматическим выбором рабочего узла. Перед подключением проверяется возраст профиля: профиль старше 6 часов сначала обновляется, затем идёт подключение.
- Список адресов профилей в настройках (добавить и удалить). Приложение пробует адреса по порядку; если один не сработал, берёт следующий.
- Настройки: язык, режим VPN или прокси, kill switch, раздельное туннелирование (выбор исключённых приложений), раздача по локальной сети, порты SOCKS5 и HTTP, адреса профилей.
- Страница поддержки с QR-кодом Monero, адресом и кнопкой копирования.
- Встроенная геоданные (`geoip.metadb`, `ASN.mmdb`, `GeoSite.dat`), чтобы профиль применялся без лишних загрузок.
- Переопределение DNS, разрешение идёт через выбранный прокси (режим fake-ip).
- Внутренняя проверка связи с YouTube и Facebook (не видна в интерфейсе) подтверждает подключение и при ошибке переключается на следующий источник.
- Фоновый сервис с уведомлением и тёплым видом «ночи Ялды» с флипбордом подключения: ширина не меняется, при перевороте букв слышен щелчок.
- После подключения приложение показывает публичный IP и страну.
- Настройки предупреждают, если Android может остановить VPN для экономии заряда, и открывают системный экран.
- Приложение проверяет релизы на GitHub, скачивает APK для этого телефона и передаёт его установщику.

## Релизы
Каждый тег, начинающийся с `v`, собирает ядро и приложение в GitHub Actions для `armeabi-v7a` и
`arm64-v8a`, затем публикует `YaldaVPN-<version>-armeabi-v7a.apk`, `YaldaVPN-<version>-arm64-v8a.apk` и
`YaldaVPN-<version>-universal.apk` в релизе. APK подписаны `app/yalda-release.jks`, поэтому новая версия
ставится поверх старой.

## Устройство
- `native-jni/`: JNI-слой на Rust (`libcore_jni.so`), отдающий C ABI ядра Concord в Java.
- `core/concord/`: исходники Concord, из которых в CI собирается библиотека для Android.
- `app/src/main/jniLibs/armeabi-v7a/`: готовые `libconcord.so` и `libcore_jni.so` для локальных сборок.
- `app/src/main/java/com/yalda/vpn/`:
  - `CoreClient.java`: клиент JSON-RPC поверх сессии Concord.
  - `YaldaVpnService.java`: VPN-сервис, жизненный цикл ядра, выбор узла, подготовка DNS и профиля.
  - `MainActivity.java`: главный экран и сценарий подключения.
  - `SettingsActivity.java`, `SplitTunnelActivity.java`, `DonateActivity.java`: настройки, выбор исключённых приложений и страница поддержки.
  - `Settings.java`, `Lang.java`: сохранённые настройки и язык внутри приложения.
  - `YamlFetcher.java`, `NetworkCheck.java`: загрузка профиля и проверки связи.
  - `Mobile.java`, `FrameReceiver.java`, `PlatformHost.java`: классы, к которым обращается JNI.
- `app/src/main/assets/geo/`: геоданные, копируются в файлы приложения при первом подключении.
- `app/src/main/assets/default_profile.yaml`: резервный профиль.

## Сборка релизных APK
Скрипт собирает все три файла:

```
scripts/build-release-apks.sh
```

Нужны `cargo` с `cargo-ndk` (`cargo install cargo-ndk`), NDK для Android, `ANDROID_HOME` и Gradle 8.9+.
Результат: `out/YaldaVPN-<version>-<abi>.apk`.

## Сборка отладочной версии
```
ANDROID_HOME=~/android-sdk gradle assembleDebug
```

Файл: `app/build/outputs/apk/debug/app-debug.apk`.
