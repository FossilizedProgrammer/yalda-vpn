#!/usr/bin/env bash
# Builds the release APKs for armeabi-v7a, arm64-v8a and universal.
#
# Needs: cargo with cargo-ndk (cargo install cargo-ndk), the Android NDK,
# ANDROID_HOME or ANDROID_SDK_ROOT set, and Gradle 8.9+ in PATH (or GRADLE set).
#
#   scripts/build-release-apks.sh
#
# Output: out/YaldaVPN-<version>-<abi>.apk
set -euo pipefail

root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$root"

sdk="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
if [ -z "$sdk" ]; then
  echo "Set ANDROID_HOME to your Android SDK." >&2
  exit 1
fi

ndk="${ANDROID_NDK_HOME:-${ANDROID_NDK_ROOT:-}}"
if [ -z "$ndk" ]; then
  ndk="$(ls -d "$sdk"/ndk/* 2>/dev/null | sort -V | tail -1 || true)"
fi
if [ -z "$ndk" ]; then
  echo "No NDK under $sdk/ndk. Install one with sdkmanager." >&2
  exit 1
fi
export ANDROID_NDK_HOME="$ndk" ANDROID_NDK_ROOT="$ndk"
export ANDROID_HOME="$sdk" ANDROID_SDK_ROOT="$sdk"

gradle="${GRADLE:-gradle}"
api=24

version="$(grep -oE 'versionName "[0-9]+\.[0-9]+\.[0-9]+' app/build.gradle | grep -oE '[0-9]+\.[0-9]+\.[0-9]+')"

echo "==> Core library for both ABIs"
(cd core/concord && cargo ndk -t armv7-linux-androideabi -t arm64-v8a \
  --platform "$api" -o "$root/native-libs" build --release -p concord-android)

echo "==> JNI glue for both ABIs"
(cd native-jni
 for abi in armeabi-v7a arm64-v8a; do
   if [ "$abi" = "armeabi-v7a" ]; then triple=armv7-linux-androideabi; else triple=aarch64-linux-android; fi
   echo "    $abi"
   CONCORD_LIB_DIR="$root/native-libs/$abi" cargo ndk -t "$triple" \
     --platform "$api" -o "$root/app/src/main/jniLibs" build --release
 done)

echo "==> Bundle libconcord.so alongside the JNI glue"
for abi in armeabi-v7a arm64-v8a; do
  cp "$root/native-libs/$abi/libconcord.so" "$root/app/src/main/jniLibs/$abi/libconcord.so"
  if [ "$abi" = "armeabi-v7a" ]; then triple=arm-linux-androideabi; else triple=aarch64-linux-android; fi
  libcxx=$(find "$ndk" -path "*$triple*" -name "libc++_shared.so" | head -1)
  echo "    libc++_shared.so for $abi: $libcxx"
  cp "$libcxx" "$root/app/src/main/jniLibs/$abi/libc++_shared.so"
done

echo "==> Release APKs"
"$gradle" --no-daemon :app:assembleRelease

mkdir -p out
for abi in armeabi-v7a arm64-v8a universal; do
  cp "app/build/outputs/apk/release/app-$abi-release.apk" "out/YaldaVPN-$version-$abi.apk"
done

echo "==> Done"
ls -l out
