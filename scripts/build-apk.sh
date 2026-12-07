#!/usr/bin/env bash
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
APP="$ROOT/android/app"
STUBS="$ROOT/android/stubs"
BUILD="$ROOT/android/build"
DIST="$ROOT/dist"

: "${JAVA_HOME:=/Users/blacksoil/.re-tools/jdk-21.0.13.1+2/Contents/Home}"
: "${ANDROID_HOME:=/Users/blacksoil/.re-tools/sdk}"
: "${BUILD_TOOLS:=$ANDROID_HOME/build-tools/35.0.0}"
: "${SDK_JAR:=$ANDROID_HOME/platforms/android-35/android.jar}"
if [ ! -f "$SDK_JAR" ]; then
  SDK_JAR="$ANDROID_HOME/platforms/android-34/android.jar"
fi

export PATH="$JAVA_HOME/bin:$PATH"

rm -rf "$BUILD"
mkdir -p "$BUILD/stubs" "$BUILD/classes" "$BUILD/dex" "$BUILD/apk-stage/lib/arm64-v8a" "$DIST"

cp "$ROOT/scripts/radio-ctl.sh" "$APP/src/main/assets/radio-ctl.sh"
cp "$ROOT/drivers/drivers-manifest.json" "$APP/src/main/assets/drivers-manifest.json"

javac --release 8 -encoding UTF-8 -d "$BUILD/stubs" \
  "$STUBS"/de/robv/android/xposed/*.java \
  "$STUBS"/de/robv/android/xposed/callbacks/*.java

"$BUILD_TOOLS/aapt2" compile --dir "$APP/src/main/res" -o "$BUILD/res.zip"
"$BUILD_TOOLS/aapt2" link -I "$SDK_JAR" \
  --manifest "$APP/AndroidManifest.xml" \
  -A "$APP/src/main/assets" \
  --java "$BUILD/gen" \
  -o "$BUILD/unsigned.apk" \
  "$BUILD/res.zip"

javac --release 8 -encoding UTF-8 -cp "$SDK_JAR:$BUILD/stubs" -d "$BUILD/classes" \
  "$BUILD/gen"/dev/limoest/airbridge/*.java \
  "$APP/src/main/java/dev/limoest/airbridge/"*.java

"$BUILD_TOOLS/d8" --lib "$SDK_JAR" --classpath "$BUILD/stubs" --min-api 33 \
  --output "$BUILD/dex" \
  "$BUILD/classes"/dev/limoest/airbridge/*.class

(cd "$BUILD/dex" && zip -q "$BUILD/unsigned.apk" classes*.dex)

if [ -f "$DIST/airbridged" ]; then
  cp "$DIST/airbridged" "$BUILD/apk-stage/lib/arm64-v8a/libairbridged.so"
  (cd "$BUILD/apk-stage" && zip -q -0 "$BUILD/unsigned.apk" lib/arm64-v8a/libairbridged.so)
fi

"$BUILD_TOOLS/zipalign" -f 4 "$BUILD/unsigned.apk" "$BUILD/aligned.apk"

KS="${SIGN_KEYSTORE:-$ROOT/android/debug-release.jks}"
KS_PASS="${SIGN_PASS:-airbridge-key}"
if [ ! -f "$KS" ]; then
  keytool -genkeypair -keystore "$KS" -storepass "$KS_PASS" -keypass "$KS_PASS" \
    -alias airbridge -dname "CN=AirBridge" -keyalg RSA -keysize 2048 -validity 3650
fi

"$BUILD_TOOLS/apksigner" sign --ks "$KS" --ks-pass "pass:$KS_PASS" \
  --out "$DIST/AirBridge.apk" "$BUILD/aligned.apk"
"$BUILD_TOOLS/apksigner" verify "$DIST/AirBridge.apk"
rm -f "$DIST/AirBridge.apk.idsig"
ls -lh "$DIST/AirBridge.apk"
