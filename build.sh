#!/usr/bin/env bash
set -euo pipefail

DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
SDK="/opt/android-sdk"
BT="$SDK/build-tools/35.0.0"
PLATFORM="$SDK/platforms/android-34/android.jar"
OUT="$DIR/build"
APK_UNALIGNED="$OUT/PopupBlur-v5-unaligned.apk"
APK_ALIGNED="$OUT/PopupBlur-v5-aligned.apk"
APK_SIGNED="$DIR/PopupBlur-v5.apk"
KEYSTORE="$DIR/popupblur.keystore"

rm -rf "$OUT"
mkdir -p "$OUT/res_compiled" "$OUT/classes_stubs" "$OUT/classes_app" "$OUT/dex"

# 1. Compile & link resources with aapt2
"$BT/aapt2" compile --dir "$DIR/res" -o "$OUT/res_compiled/res.zip"
"$BT/aapt2" link \
  -o "$APK_UNALIGNED" \
  -I "$PLATFORM" \
  --manifest "$DIR/AndroidManifest.xml" \
  --min-sdk-version 27 \
  --target-sdk-version 34 \
  --java "$OUT/gen" \
  -A "$DIR/assets" \
  "$OUT/res_compiled/res.zip"

# 2. Compile compile-only Xposed stubs
javac -source 8 -target 8 -bootclasspath "$PLATFORM" \
  -d "$OUT/classes_stubs" \
  $(find "$DIR/stubs" -name "*.java")

# 3. Compile module source against android.jar + stubs
javac -source 8 -target 8 -bootclasspath "$PLATFORM" \
  -cp "$OUT/classes_stubs" \
  -d "$OUT/classes_app" \
  $(find "$DIR/src" -name "*.java")

# 4. Dex ONLY app classes (never bundle Xposed API stubs!)
"$BT/d8" \
  --min-api 27 \
  --lib "$PLATFORM" \
  --classpath "$OUT/classes_stubs" \
  --output "$OUT/dex" \
  $(find "$OUT/classes_app" -name "*.class")

# 5. Add classes.dex to APK
zip -q -j "$APK_UNALIGNED" "$OUT/dex/classes.dex"

# 6. Align APK
"$BT/zipalign" -f -p 4 "$APK_UNALIGNED" "$APK_ALIGNED"

# 7. Generate keystore if missing & sign with v1+v2+v3
if [ ! -f "$KEYSTORE" ]; then
  keytool -genkeypair -v \
    -keystore "$KEYSTORE" \
    -storepass android \
    -keypass android \
    -alias popupblur \
    -keyalg RSA \
    -keysize 2048 \
    -validity 10000 \
    -dname "CN=PopupBlur" >/dev/null 2>&1
fi

"$BT/apksigner" sign \
  --ks "$KEYSTORE" \
  --ks-pass pass:android \
  --key-pass pass:android \
  --ks-key-alias popupblur \
  --v1-signing-enabled true \
  --v2-signing-enabled true \
  --v3-signing-enabled true \
  --out "$APK_SIGNED" \
  "$APK_ALIGNED"

echo "Built: $APK_SIGNED"
ls -lh "$APK_SIGNED"
