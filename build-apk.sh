#!/usr/bin/env bash
# 不用 Gradle，手动编译 APK（需要 JDK 17 + Android SDK platform 34 / build-tools 34）
set -euo pipefail
cd "$(dirname "$0")"

export JAVA_HOME="${JAVA_HOME:-$HOME/jdk17}"
export PATH="$JAVA_HOME/bin:$PATH"
ANDROID_HOME="${ANDROID_HOME:-$HOME/android-sdk}"
ANDROID_JAR="$ANDROID_HOME/platforms/android-34/android.jar"
BT="$ANDROID_HOME/build-tools/34.0.0"
OUT=build-manual
rm -rf "$OUT" && mkdir -p "$OUT/classes"

# 1. 编译 Java
javac -encoding UTF-8 -source 8 -target 8 -cp "$ANDROID_JAR" -d "$OUT/classes" \
    $(find app/src/main/java -name "*.java")

# 2. 转成 dex
"$BT/d8" --lib "$ANDROID_JAR" --min-api 21 --output "$OUT" \
    $(find "$OUT/classes" -name '*.class')

# 3. 打包资源 + Manifest
"$BT/aapt2" compile --dir app/src/main/res -o "$OUT/res.zip"
"$BT/aapt2" link -I "$ANDROID_JAR" \
    --manifest app/src/main/AndroidManifest.xml \
    -o "$OUT/unsigned.apk" "$OUT/res.zip"

# 4. 塞入 classes.dex 并对齐
(cd "$OUT" && zip -q unsigned.apk classes.dex)
"$BT/zipalign" -f 4 "$OUT/unsigned.apk" "$OUT/aligned.apk"

# 5. 调试签名（keystore 固定放在项目根目录，不要随 build-manual 一起删，
#    否则每次签名都变，用户无法覆盖安装升级）
if [ ! -f debug.keystore ]; then
    keytool -genkeypair -keystore debug.keystore \
        -storepass android -keypass android -alias androiddebugkey \
        -keyalg RSA -keysize 2048 -validity 10000 \
        -dname "CN=Android Debug,O=Android,C=US" > /dev/null 2>&1
fi
"$BT/apksigner" sign --ks debug.keystore \
    --ks-pass pass:android --key-pass pass:android \
    --out nfc-simulator.apk "$OUT/aligned.apk"

"$BT/apksigner" verify nfc-simulator.apk
echo "OK: $(pwd)/nfc-simulator.apk"
