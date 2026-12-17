#!/usr/bin/env bash
# Build AI额度悬浮助手 without Gradle: aapt2 + javac + d8 + zipalign + apksigner.
# Requires JDK 17 and Android SDK build-tools 34.0.0 + platform android-34.
# Override locations with JAVA_HOME / ANDROID_HOME (or ANDROID_SDK_ROOT) /
# BUILD_TOOLS_VERSION / KEYSTORE / KEYSTORE_PASS / KEY_ALIAS / KEY_PASS.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")" && pwd)"
OUT="$ROOT/build"
SDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/workspace/android-build/sdk}}"
BT="$SDK/build-tools/${BUILD_TOOLS_VERSION:-34.0.0}"
ANDROID_JAR="$SDK/platforms/android-34/android.jar"
if [ -z "${JAVA_HOME:-}" ] && [ -d "$HOME/workspace/android-build/tools/jdk-17.0.21.1+2" ]; then
  export JAVA_HOME="$HOME/workspace/android-build/tools/jdk-17.0.21.1+2"
fi
[ -n "${JAVA_HOME:-}" ] && export PATH="$JAVA_HOME/bin:$PATH"
KEYSTORE="${KEYSTORE:-$HOME/workspace/android-build/build/debug.keystore}"
rm -rf "$OUT"
mkdir -p "$OUT/classes" "$OUT/gen"
"$BT/aapt2" compile --dir "$ROOT/app/res" -o "$OUT/res.zip"
"$BT/aapt2" link -o "$OUT/app-unsigned.apk" -I "$ANDROID_JAR" \
  --manifest "$ROOT/app/AndroidManifest.xml" \
  --java "$OUT/gen" \
  --min-sdk-version 26 --target-sdk-version 34 --version-code 4 --version-name 1.3 \
  "$OUT/res.zip"
find "$ROOT/app/src" "$OUT/gen" -name '*.java' > "$OUT/sources.txt"
javac -encoding UTF-8 -source 8 -target 8 -cp "$ANDROID_JAR" -d "$OUT/classes" @"$OUT/sources.txt"
"$BT/d8" --min-api 26 --lib "$ANDROID_JAR" --output "$OUT" $(find "$OUT/classes" -name '*.class')
cd "$OUT"
zip -q app-unsigned.apk classes.dex
"$BT/zipalign" -f -p 4 "$OUT/app-unsigned.apk" "$OUT/app-aligned.apk"
"$BT/apksigner" sign --ks "$KEYSTORE" \
  --ks-pass "pass:${KEYSTORE_PASS:-android}" --key-pass "pass:${KEY_PASS:-android}" \
  ${KEY_ALIAS:+--ks-key-alias "$KEY_ALIAS"} \
  --out "$OUT/aiquota.apk" "$OUT/app-aligned.apk"
"$BT/apksigner" verify "$OUT/aiquota.apk" && echo SIGN_OK
"$BT/aapt2" dump badging "$OUT/aiquota.apk" > "$OUT/badging.txt"
head -2 "$OUT/badging.txt"
ls -lh "$OUT/aiquota.apk"
sha256sum "$OUT/aiquota.apk"
echo BUILD_OK
