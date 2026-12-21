# یلدا وی‌پی‌ان

کلاینت وی‌پی‌ان اندروید با نام «یلدا وی‌پی‌ان» (پکیج `com.yalda.vpn`)، ساخته‌شده روی هستهٔ
[Concord](https://github.com/concord-net/concord). زبان‌ها: انگلیسی (پیش‌فرض)، فارسی، روسی، اسپانیایی و چینی؛
از بخش تنظیمات انتخاب می‌شود.

[English](README.md) · [Русский](README.ru.md) · [Español](README.es.md) · [中文](README.zh.md)

## امکانات
- اتصال با یک لمس و انتخاب خودکار نود سالم. پیش از اتصال، سن پروفایل بررسی می‌شود: اگر پروفایل قدیمی‌تر از ۶ ساعت باشد، اول به‌روزرسانی می‌شود و بعد اتصال برقرار می‌شود.
- فهرست آدرس پروفایل در تنظیمات (افزودن و حذف). برنامه آدرس‌ها را به ترتیب امتحان می‌کند و اگر یکی نشد، سراغ بعدی می‌رود.
- تنظیمات: زبان، حالت وی‌پی‌ان یا پروکسی، کلید قطع اضطراری، تفکیک ترافیک (انتخاب برنامه‌های مستثنی)، اشتراک در شبکه محلی، انتخاب پورت SOCKS5 و HTTP، آدرس‌های پروفایل.
- صفحهٔ حمایت با کد QR مونرو، آدرس و دکمهٔ کپی.
- داده‌های جغرافیایی همراه برنامه (`geoip.metadb`، `ASN.mmdb`، `GeoSite.dat`) تا پروفایل بدون دانلود اضافه اعمال شود.
- تغییر DNS که از طریق پروکسی انتخاب‌شده حل می‌شود (حالت fake-ip).
- تست داخلی اتصال به یوتیوب و فیسبوک (در رابط کاربری دیده نمی‌شود) که اتصال را بررسی می‌کند و در صورت خطا سراغ منبع بعدی می‌رود.
- سرویس پیش‌زمینه با اعلان و ظاهر گرم یلدا، با تختهٔ فلپ‌فلاپ که عرضش ثابت می‌ماند و هنگام چرخش حروف صدا می‌دهد.
- بعد از اتصال، آی‌پی عمومی و کشور آن نشان داده می‌شود.
- اگر اندروید برای صرفه‌جویی باتری ممکن است وی‌پی‌ان را متوقف کند، تنظیمات هشدار می‌دهد و صفحهٔ سیستم را باز می‌کند.
- برنامه نسخه‌های گیت‌هاب را بررسی می‌کند، APK مناسب گوشی را دانلود می‌کند و به نصب‌کننده می‌سپارد.

## انتشار
هر تگ که با `v` شروع شود، هسته و برنامه را در GitHub Actions برای `armeabi-v7a` و `arm64-v8a` می‌سازد و این فایل‌ها را روی همان اجرا منتشر می‌کند:
`YaldaVPN-<version>-armeabi-v7a.apk`، `YaldaVPN-<version>-arm64-v8a.apk` و `YaldaVPN-<version>-universal.apk`.
APKهای ریلیز با `app/yalda-release.jks` امضا می‌شوند، پس نسخهٔ تازه روی نسخهٔ قبلی نصب می‌شود.

## ساختار
- `native-jni/`: پل JNI در Rust (`libcore_jni.so`) که C ABI هستهٔ Concord را به جاوا می‌دهد.
- `core/concord/`: سورس Concord که کتابخانهٔ اندروید در CI از آن ساخته می‌شود.
- `app/src/main/jniLibs/armeabi-v7a/`: `libconcord.so` و `libcore_jni.so` آماده برای بیلدهای محلی.
- `app/src/main/java/com/yalda/vpn/`:
  - `CoreClient.java`: کلاینت JSON-RPC روی کال‌بک نشست Concord.
  - `YaldaVpnService.java`: سرویس وی‌پی‌ان، چرخهٔ عمر هسته، انتخاب نود، آماده‌سازی DNS و پروفایل.
  - `MainActivity.java`: صفحهٔ اصلی و مسیر اتصال.
  - `SettingsActivity.java`، `SplitTunnelActivity.java`، `DonateActivity.java`: تنظیمات، انتخاب برنامه‌های مستثنی و صفحهٔ حمایت.
  - `Settings.java`، `Lang.java`: تنظیمات ذخیره‌شده و زبان درون‌برنامه‌ای.
  - `YamlFetcher.java`، `NetworkCheck.java`: دانلود پروفایل و تست اتصال.
  - `Mobile.java`، `FrameReceiver.java`، `PlatformHost.java`: کلاس‌هایی که JNI به آن‌ها وصل می‌شود.
- `app/src/main/assets/geo/`: داده‌های جغرافیایی که اولین اتصال در پوشهٔ برنامه کپی می‌شود.
- `app/src/main/assets/default_profile.yaml`: پروفایل پشتیبان.

## ساخت APKهای ریلیز
اسکریپت هر سه فایل را می‌سازد:

```
scripts/build-release-apks.sh
```

پیش‌نیازها: `cargo` با `cargo-ndk` (`cargo install cargo-ndk`)، NDK اندروید، `ANDROID_HOME` و Gradle 8.9+.
خروجی در `out/YaldaVPN-<version>-<abi>.apk` است.

## ساخت نسخهٔ آزمایشی
```
ANDROID_HOME=~/android-sdk gradle assembleDebug
```

خروجی: `app/build/outputs/apk/debug/app-debug.apk`.
