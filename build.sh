#!/bin/bash
# 打包脚本：纯 JDK + Android SDK，不依赖 Gradle
set -e

APP_DIR="/c/Users/13704/WorkBuddy/2026-11-08-15-48-15/android-app"
SDK="$APP_DIR/sdk"
BT="$SDK/build-tools/36.1.0"
PLATFORM="$SDK/platforms/android-34/android.jar"
JAVA_BIN="/d/实训/Java/bin"
OUT="$APP_DIR/build"

export JAVA_HOME="D:\\实训\\Java"

cd "$APP_DIR"
rm -rf "$OUT"
mkdir -p "$OUT/gen" "$OUT/classes" "$OUT/dex"

echo "[1/7] aapt2 compile + link"
"$BT/aapt2.exe" compile --dir "$APP_DIR/res" -o "$OUT/res.zip"
"$BT/aapt2.exe" link -o "$OUT/base.apk" \
    --manifest "$APP_DIR/AndroidManifest.xml" \
    -I "$PLATFORM" \
    --java "$OUT/gen" \
    --auto-add-overlay \
    "$OUT/res.zip"

echo "[2/7] javac"
SRC_FILES=$(find "$APP_DIR/src" "$OUT/gen" -name "*.java")
"$JAVA_BIN/javac.exe" -g -source 8 -target 8 -nowarn -encoding UTF-8 \
    -bootclasspath "$PLATFORM" -cp "$PLATFORM" \
    -d "$OUT/classes" $SRC_FILES 2>&1 | grep -v "^Note:" || true

echo "[3/7] d8"
CLASS_FILES=$(find "$OUT/classes" -name "*.class")
"$BT/d8.bat" --lib "$PLATFORM" --min-api 29 --release \
    --output "$OUT/dex" $CLASS_FILES

echo "[4/7] 打包 dex"
python - "$OUT" <<'PY'
import sys, shutil, zipfile, os
out = sys.argv[1]
src = os.path.join(out, "base.apk")
dst = os.path.join(out, "unsigned.apk")
shutil.copy(src, dst)
with zipfile.ZipFile(dst, "a", zipfile.ZIP_DEFLATED) as z:
    z.write(os.path.join(out, "dex", "classes.dex"), "classes.dex")
print("  dex 已写入")
PY

echo "[5/7] zipalign"
"$BT/zipalign.exe" -f 4 "$OUT/unsigned.apk" "$OUT/aligned.apk"

echo "[6/7] keystore"
if [ ! -f "$APP_DIR/keystore.jks" ]; then
    "$JAVA_BIN/keytool.exe" -genkeypair -keystore "$APP_DIR/keystore.jks" \
        -alias yisheng -keyalg RSA -keysize 2048 -validity 10000 \
        -storepass yisheng2024 -keypass yisheng2024 \
        -dname "CN=Yisheng, OU=Dev, O=Yisheng, L=Beijing, ST=Beijing, C=CN" 2>&1 | tail -2
fi

echo "[7/7] apksigner"
"$BT/apksigner.bat" sign \
    --ks "$APP_DIR/keystore.jks" \
    --ks-pass pass:yisheng2024 \
    --key-pass pass:yisheng2024 \
    --out "$APP_DIR/yisheng-probe.apk" \
    "$OUT/aligned.apk"

echo ""
echo "=== 完成 ==="
ls -lh "$APP_DIR/yisheng-probe.apk"
"$BT/apksigner.bat" verify --print-certs "$APP_DIR/yisheng-probe.apk" 2>&1 | head -4
