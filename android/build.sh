#!/bin/bash
# Manual APK build pipeline: aapt2 -> javac -> d8 -> zipalign -> apksigner
# (Gradle not required; zero external dependencies, framework APIs only.)
set -euo pipefail

TOOLCHAIN="$HOME/workspace/android-toolchain"
export JAVA_HOME="$TOOLCHAIN/jdk17"
export PATH="$JAVA_HOME/bin:$PATH"
BT="$TOOLCHAIN/android-sdk/build-tools/34.0.0"
ANDROID_JAR="$TOOLCHAIN/android-sdk/platforms/android-34/android.jar"
PROJ="$HOME/workspace/universal-bridge"
BUILD="$PROJ/build"
rm -rf "$BUILD"
mkdir -p "$BUILD/gen" "$BUILD/classes" "$BUILD/dex"

echo "== aapt2 compile =="
"$BT/aapt2" compile --dir "$PROJ/res" -o "$BUILD/res.zip"

echo "== aapt2 link =="
"$BT/aapt2" link \
  -o "$BUILD/unsigned.apk" \
  -I "$ANDROID_JAR" \
  --manifest "$PROJ/AndroidManifest.xml" \
  --java "$BUILD/gen" \
  --min-sdk-version 26 \
  --target-sdk-version 34 \
  --version-code 7 \
  --version-name "0.7.0-prototype" \
  "$BUILD/res.zip"

echo "== javac =="
find "$PROJ/src" "$BUILD/gen" -name "*.java" > "$BUILD/sources.txt"
javac -encoding UTF-8 -source 1.8 -target 1.8 -classpath "$ANDROID_JAR" \
  -d "$BUILD/classes" @"$BUILD/sources.txt"

echo "== d8 =="
"$BT/d8" --lib "$ANDROID_JAR" --min-api 26 \
  --output "$BUILD/dex" $(find "$BUILD/classes" -name "*.class")

echo "== package dex =="
cd "$BUILD/dex" && zip -q "$BUILD/unsigned.apk" classes.dex && cd "$PROJ"

echo "== zipalign =="
"$BT/zipalign" -f 4 "$BUILD/unsigned.apk" "$BUILD/aligned.apk"

echo "== sign (debug key) =="
KEYSTORE="$PROJ/debug.keystore"
if [ ! -f "$KEYSTORE" ]; then
  keytool -genkeypair -keystore "$KEYSTORE" -storepass android -keypass android \
    -alias androiddebugkey -keyalg RSA -keysize 2048 -validity 10000 \
    -dname "CN=Universal Bridge Debug,O=Sufiyan,C=PK" >/dev/null 2>&1
fi
"$BT/apksigner" sign --ks "$KEYSTORE" --ks-pass pass:android --key-pass pass:android \
  --out "$PROJ/UniversalBridge-prototype.apk" "$BUILD/aligned.apk"

echo "== verify =="
"$BT/apksigner" verify --verbose "$PROJ/UniversalBridge-prototype.apk" | head -5
"$BT/aapt2" dump badging "$PROJ/UniversalBridge-prototype.apk" | head -8
ls -la "$PROJ/UniversalBridge-prototype.apk"
echo "BUILD OK"
