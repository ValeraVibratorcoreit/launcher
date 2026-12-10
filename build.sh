#!/usr/bin/env bash
# Bare-toolchain build for com.haval.launcher (no Android Studio, no Gradle):
#   aapt2 -> javac -> d8 -> zipalign -> apksigner
set -euo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
OUT="$HERE/out"
OBJ="$OUT/obj"
DEX="$OUT/dex"

# JDK 17: honour PATH, then known locations on this host / HU toolbox.
if ! command -v javac >/dev/null 2>&1; then
  for jdk in "/tmp/opencode/tools/jdk17" "$HOME/tools/jdk-17.0.21.1+2" "$HOME/tools/jdk"; do
    if [ -x "$jdk/bin/javac" ]; then
      export PATH="$jdk/bin:$PATH"
      break
    fi
  done
fi

# Android SDK: env override first, then known locations.
SDK="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-}}"
for candidate in "$SDK" "$HOME/tools/android-sdk" "/opt/android-sdk" "/usr/lib/android-sdk"; do
  if [ -n "$candidate" ] && [ -f "$candidate/platforms/android-35/android.jar" ]; then
    SDK="$candidate"
    break
  fi
done
if [ -z "$SDK" ] || [ ! -f "$SDK/platforms/android-35/android.jar" ]; then
  echo "android-35 android.jar not found; set ANDROID_SDK_ROOT" >&2
  exit 1
fi
ANDROID_JAR="$SDK/platforms/android-35/android.jar"

BT="$(ls -d "$SDK/build-tools/"*/ 2>/dev/null | sort -V | tail -n 1)"
for tool in d8 aapt2 zipalign apksigner; do
  if [ ! -x "$BT/$tool" ]; then
    echo "missing $BT/$tool" >&2
    exit 1
  fi
done
echo "SDK: $SDK"
echo "build-tools: $BT"
javac -version

rm -rf "$OUT"
mkdir -p "$OBJ" "$DEX" "$OUT/gen"

echo "==> aapt2 compile+link"
"$BT/aapt2" compile --dir "$HERE/res" -o "$OUT/compiled_res.zip"
"$BT/aapt2" link -o "$OUT/app-unsigned.apk" \
  -I "$ANDROID_JAR" \
  --manifest "$HERE/AndroidManifest.xml" \
  "$OUT/compiled_res.zip" \
  --java "$OUT/gen" \
  --min-sdk-version 28 --target-sdk-version 34 \
  --version-code "${VERSION_CODE:-15}" --version-name "${VERSION_NAME:-0.2.6}"

echo "==> javac"
find "$HERE/src" "$OUT/gen" -name '*.java' > "$OUT/sources.txt"
javac -source 8 -target 8 -nowarn \
  -cp "$ANDROID_JAR" \
  -d "$OBJ" \
  @"$OUT/sources.txt"

echo "==> d8 (min-api 28)"
"$BT/d8" --lib "$ANDROID_JAR" --min-api 28 \
  --output "$DEX" \
  $(find "$OBJ" -name '*.class')

echo "==> add classes.dex"
cp "$OUT/app-unsigned.apk" "$OUT/app-alignment.apk"
(
  cd "$DEX"
  zip -q -j "$OUT/app-alignment.apk" classes.dex
)

echo "==> zipalign"
"$BT/zipalign" -f 4 "$OUT/app-alignment.apk" "$OUT/launcher-unsigned.apk"

if [ "${1:-}" = "--release" ]; then
  : "${RELEASE_KEYSTORE:?Set RELEASE_KEYSTORE}"
  : "${RELEASE_KEY_ALIAS:?Set RELEASE_KEY_ALIAS}"
  : "${RELEASE_STORE_PASSWORD:?Set RELEASE_STORE_PASSWORD}"
  : "${RELEASE_KEY_PASSWORD:?Set RELEASE_KEY_PASSWORD}"
  "$BT/apksigner" sign --ks "$RELEASE_KEYSTORE" --ks-key-alias "$RELEASE_KEY_ALIAS" \
    --ks-pass env:RELEASE_STORE_PASSWORD --key-pass env:RELEASE_KEY_PASSWORD \
    --out "$OUT/launcher-signed.apk" "$OUT/launcher-unsigned.apk"
else
  KEYSTORE="$HERE/debug.keystore"
  if [ ! -f "$KEYSTORE" ]; then
    keytool -genkeypair -keystore "$KEYSTORE" -storepass android \
      -keypass android -alias launcher -keyalg RSA -keysize 2048 -validity 3650 \
      -dname "CN=Haval Launcher Debug" >/dev/null
  fi
  "$BT/apksigner" sign --ks "$KEYSTORE" --ks-key-alias launcher \
    --ks-pass pass:android --key-pass pass:android \
    --out "$OUT/launcher-signed.apk" "$OUT/launcher-unsigned.apk"
fi
"$BT/apksigner" verify --print-certs "$OUT/launcher-signed.apk" | head -6

echo "==> artifacts:"
ls -la "$OUT"/*.apk
