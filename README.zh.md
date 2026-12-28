# Yalda VPN

名为「Yalda VPN」的安卓 VPN 客户端（包名 `com.yalda.vpn`），基于
[Concord](https://github.com/concord-net/concord) 核心。语言：英语（默认）、波斯语、俄语、西班牙语和中文，
在设置中选择。

[English](README.md) · [فارسی](README.fa.md) · [Русский](README.ru.md) · [Español](README.es.md)

## 功能
- 一键连接，自动挑选可用节点。连接前会检查配置的年龄：超过 6 小时的配置会先更新，然后再连接。
- 在设置中管理配置网址（添加、删除）。应用按顺序尝试每个网址，某个失败就换下一个。
- 设置：语言、VPN 或代理模式、断网保护、分应用代理（选择排除的应用）、局域网共享、SOCKS5 和 HTTP 端口、配置网址。
- 支持页面带 Monero 二维码、地址和复制按钮。
- 内置地理数据（`geoip.metadb`、`ASN.mmdb`、`GeoSite.dat`），配置无需额外下载即可生效。
- 自带 DNS，通过所选代理解析（fake-ip 模式）。
- 内部 YouTube 和 Facebook 连通性检查（界面不显示），验证连接并在失败时切换到下一个来源。
- 前台服务与通知，温暖的「雅尔达之夜」外观，连接开关是翻牌板样式，宽度固定，翻字母时有声音。
- 连接后显示公网 IP 及其所在国家。
- 如果安卓可能为了省电停止 VPN，设置页会提示并打开系统页面。
- 应用检查 GitHub 上的新版本，下载适合本机的 APK 并交给安装程序。

## 发布
每个以 `v` 开头的标签都会让 GitHub Actions 为 `armeabi-v7a` 和 `arm64-v8a` 编译核心与应用，并在该版本中发布：
`YaldaVPN-<version>-armeabi-v7a.apk`、`YaldaVPN-<version>-arm64-v8a.apk` 和 `YaldaVPN-<version>-universal.apk`。
发布用的 APK 由 `app/yalda-release.jks` 签名，因此新版本可以直接覆盖旧版本安装。

## 目录结构
- `native-jni/`：Rust 写的 JNI 桥（`libcore_jni.so`），把 Concord 的 C ABI 提供给 Java。
- `core/concord/`：CI 用来编译安卓库的 Concord 源码。
- `app/src/main/jniLibs/armeabi-v7a/`：本地编译用的 `libconcord.so` 和 `libcore_jni.so`。
- `app/src/main/java/com/yalda/vpn/`：
  - `CoreClient.java`：基于 Concord 会话的 JSON-RPC 客户端。
  - `YaldaVpnService.java`：VPN 服务、核心生命周期、节点选择、DNS 与配置准备。
  - `MainActivity.java`：主界面与连接流程。
  - `SettingsActivity.java`、`SplitTunnelActivity.java`、`DonateActivity.java`：设置、排除应用选择和 支持页面。
  - `Settings.java`、`Lang.java`：保存的设置与应用内语言。
  - `YamlFetcher.java`、`NetworkCheck.java`：配置下载与连通性检查。
  - `Mobile.java`、`FrameReceiver.java`、`PlatformHost.java`：JNI 调用的类。
- `app/src/main/assets/geo/`：首次连接时复制到应用目录的地理数据。
- `app/src/main/assets/default_profile.yaml`：备用配置。

## 编译发布版 APK
脚本会生成三个文件：

```
scripts/build-release-apks.sh
```

需要 `cargo` 与 `cargo-ndk`（`cargo install cargo-ndk`）、安卓 NDK、`ANDROID_HOME` 和 Gradle 8.9+。
输出在 `out/YaldaVPN-<version>-<abi>.apk`。

## 编译调试版
```
ANDROID_HOME=~/android-sdk gradle assembleDebug
```

输出：`app/build/outputs/apk/debug/app-debug.apk`。
