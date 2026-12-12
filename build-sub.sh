#!/bin/bash
# 译声实时字幕版打包：sherpa-onnx(Zipformer) + 本地翻译模型，纯 JDK + Android SDK，不依赖 Gradle
set -e

# —— 路径自动探测：不再写死某台电脑的绝对路径，协作者 clone 后开箱即用 ——
# 脚本所在目录即 android-app 根目录
APP_DIR="$(cd "$(dirname "$0")" && pwd)"
SDK="$APP_DIR/sdk"
BT="$SDK/build-tools/36.1.0"
PLATFORM="$SDK/platforms/android-34/android.jar"
OUT="$APP_DIR/build-sub"
SHERPA="$APP_DIR/deps/sherpa"
KOTLIN="$APP_DIR/deps/kotlin/kotlin-stdlib-1.9.24.jar"

# JDK：优先用环境变量 JAVA_HOME；未设置则回退到常见位置；仍找不到就报错提示
if [ -n "$JAVA_HOME" ] && [ -x "$JAVA_HOME/bin/javac.exe" ]; then
    JDK_ROOT="$JAVA_HOME"
elif [ -n "$JAVA_HOME" ] && [ -x "$JAVA_HOME/bin/javac" ]; then
    JDK_ROOT="$JAVA_HOME"
elif [ -x "/d/实训/Java/bin/javac.exe" ]; then
    JDK_ROOT="/d/实训/Java"
else
    echo "!! 找不到 JDK。请先安装 JDK 21，并设置 JAVA_HOME 环境变量（或用 export JAVA_HOME=... 指定）。"
    exit 1
fi
JAVA_BIN="$JDK_ROOT/bin"
# JAVA_HOME 指向 JDK 根目录（d8/keytool 要求），Windows 下需反斜杠格式
export JAVA_HOME="$(cygpath -w "$JDK_ROOT" 2>/dev/null || echo "$JDK_ROOT" | sed 's#^\([A-Za-z]\):/#\1:\\\\#' | sed 's#/#\\\\#g' | sed 's#\\\\$##')"

# 产物文件名带上版本号：同名文件会被手机的下载管理器判定为「已经有了」而不再下载
VERSION=$(grep -oE 'android:versionName="[^"]+"' "$APP_DIR/AndroidManifestSub.xml" | head -1 | cut -d'"' -f2)
APK_OUT="$APP_DIR/yisheng-$VERSION.apk"
echo "版本 $VERSION → $(basename "$APK_OUT")"

# javac / d8 都是 Windows 程序，必须喂 Windows 路径
if command -v cygpath >/dev/null 2>&1; then
    PLATFORM_W=$(cygpath -w "$PLATFORM")
else
    PLATFORM_W="$PLATFORM"
fi

cd "$APP_DIR"
rm -rf "$OUT"
mkdir -p "$OUT/gen" "$OUT/classes" "$OUT/dex" "$OUT/aar"

# Fetch and verify the multilingual Whisper model before packaging.
python "$APP_DIR/fetch_whisper.py"
echo "[1/9] 解包 sherpa(static-link) / ORT(1.19.2 完整)"
# sherpa 用 static-link 版：ORT 静态链接进 libsherpa-onnx-jni.so，不再依赖外部 libonnxruntime.so
# 翻译用 1.19.2 完整版：libonnxruntime.so + libonnxruntime4j_jni.so 自洽配对
python - "$SHERPA" "$APP_DIR/deps/ort.aar" "$OUT/aar" <<'PY'
import sys, zipfile, os, shutil
sherpa_dir, ort_aar, out = sys.argv[1], sys.argv[2], sys.argv[3]

static_aar = os.path.join(sherpa_dir, "sherpa-onnx-static-link-onnxruntime-2.0.3.aar")
with zipfile.ZipFile(static_aar) as z:
    z.extract("classes.jar", out)
    shutil.move(os.path.join(out, "classes.jar"), os.path.join(out, "sherpa.jar"))
    z.extract("jni/arm64-v8a/libsherpa-onnx-jni.so", out)
    shutil.move(os.path.join(out, "jni/arm64-v8a/libsherpa-onnx-jni.so"),
                os.path.join(out, "libsherpa-onnx-jni.so"))

with zipfile.ZipFile(ort_aar) as z:
    for src, dst in [
        ("classes.jar", "ort.jar"),
        ("jni/arm64-v8a/libonnxruntime.so", "libonnxruntime.so"),
        ("jni/arm64-v8a/libonnxruntime4j_jni.so", "libonnxruntime4j_jni.so"),
    ]:
        with z.open(src) as s, open(os.path.join(out, dst), "wb") as d:
            d.write(s.read())

need = ["sherpa.jar", "ort.jar", "libonnxruntime.so", "libsherpa-onnx-jni.so", "libonnxruntime4j_jni.so"]
for f in need:
    p = os.path.join(out, f)
    if not os.path.exists(p) or os.path.getsize(p) == 0:
        raise SystemExit("缺少必需文件: " + f)
print("  jar + so 已就绪（sherpa static-link + 翻译 1.19.2 完整版）")
PY

echo "[2/9] aapt2 compile + link（含 assets 模型）"
"$BT/aapt2.exe" compile --dir "$APP_DIR/res" -o "$OUT/res.zip"
"$BT/aapt2.exe" link -o "$OUT/base.apk" \
    --manifest "$APP_DIR/AndroidManifestSub.xml" \
    -I "$PLATFORM" \
    -A "$APP_DIR/assets" \
    --java "$OUT/gen" \
    --auto-add-overlay \
    "$OUT/res.zip"

echo "[3/9] javac"
SRC_FILES=$(find "$APP_DIR/src/com/yisheng/sub" "$APP_DIR/src/com/yisheng/mt" "$OUT/gen" -name "*.java")
rm -rf "$OUT/classes"
mkdir -p "$OUT/classes"
# 注意：编译失败必须让脚本停下，绝不能再把错误吞掉
CP_W="$PLATFORM_W;$(cygpath -w "$OUT/aar/sherpa.jar");$(cygpath -w "$OUT/aar/ort.jar");$(cygpath -w "$KOTLIN")"
"$JAVA_BIN/javac.exe" -g --release 8 -nowarn -encoding UTF-8 \
    \
    -cp "$CP_W" \
    -d "$(cygpath -w "$OUT/classes")" $SRC_FILES
CLASS_COUNT=$(find "$OUT/classes" -name "*.class" | wc -l | tr -d ' ')
echo "  编译产出 $CLASS_COUNT 个 class"
if [ "$CLASS_COUNT" -lt 4 ]; then
    echo "!! 编译产出异常，停止打包"
    exit 1
fi

echo "[4/9] d8（合并 sherpa + kotlin-stdlib + ORT 类）"
CLASS_FILES=$(find "$OUT/classes" -name "*.class")
"$BT/d8.bat" --lib "$PLATFORM_W" --min-api 29 --release \
    --output "$(cygpath -w "$OUT/dex")" $CLASS_FILES \
    "$(cygpath -w "$OUT/aar/sherpa.jar")" \
    "$(cygpath -w "$OUT/aar/ort.jar")" \
    "$(cygpath -w "$KOTLIN")"

echo "[5/9] 校验 dex"
"$BT/dexdump.exe" "$OUT/dex/classes.dex" 2>/dev/null | grep -q "Lcom/yisheng/sub/MainActivity;" \
    || { echo "!! dex 里没有 MainActivity，停止打包"; exit 1; }
"$BT/dexdump.exe" "$OUT/dex/classes.dex" 2>/dev/null | grep -q "Lcom/yisheng/mt/Translator;" \
    || { echo "!! dex 里没有翻译器，停止打包"; exit 1; }
"$BT/dexdump.exe" "$OUT/dex/classes.dex" 2>/dev/null | grep -q "Lcom/k2fsa/sherpa/onnx/OnlineRecognizer;" \
    || { echo "!! dex 里没有 sherpa OnlineRecognizer，停止打包"; exit 1; }
echo "  MainActivity / Translator / sherpa OnlineRecognizer 均已在 dex 中"

echo "[6/9] 组装 APK"
python - "$OUT" <<'PY'
import sys, zipfile, os
out = sys.argv[1]
src = os.path.join(out, "base.apk")
dst = os.path.join(out, "unsigned.apk")
# 重新写一遍 zip，避免 aapt2 输出里的 data descriptor 造成 header mismatch
with zipfile.ZipFile(src) as zin, zipfile.ZipFile(dst, "w") as zout:
    for item in zin.infolist():
        data = zin.read(item.filename)
        zi = zipfile.ZipInfo(item.filename, date_time=item.date_time)
        zi.compress_type = item.compress_type  # resources.arsc 必须保持 STORED
        zi.external_attr = item.external_attr
        zout.writestr(zi, data)
    for local, arc in (
        (os.path.join(out, "dex", "classes.dex"), "classes.dex"),
        (os.path.join(out, "aar", "libonnxruntime.so"), "lib/arm64-v8a/libonnxruntime.so"),
        (os.path.join(out, "aar", "libsherpa-onnx-jni.so"), "lib/arm64-v8a/libsherpa-onnx-jni.so"),
        (os.path.join(out, "aar", "libonnxruntime4j_jni.so"), "lib/arm64-v8a/libonnxruntime4j_jni.so"),
    ):
        zi = zipfile.ZipInfo(arc)
        zi.compress_type = zipfile.ZIP_DEFLATED
        with open(local, "rb") as f:
            zout.writestr(zi, f.read())
print("  dex + so 已写入")
PY

echo "[7/9] zipalign"
"$BT/zipalign.exe" -f 4 "$OUT/unsigned.apk" "$OUT/aligned.apk"

echo "[8/9] keystore"
if [ ! -f "$APP_DIR/keystore.jks" ]; then
    "$JAVA_BIN/keytool.exe" -genkeypair -keystore "$APP_DIR/keystore.jks" \
        -alias yisheng -keyalg RSA -keysize 2048 -validity 10000 \
        -storepass yisheng2024 -keypass yisheng2024 \
        -dname "CN=Yisheng, OU=Dev, O=Yisheng, L=Beijing, ST=Beijing, C=CN" 2>&1 | tail -1
fi

echo "[9/9] apksigner"
"$BT/apksigner.bat" sign \
    --ks "$APP_DIR/keystore.jks" \
    --ks-pass pass:yisheng2024 \
    --key-pass pass:yisheng2024 \
    --out "$APK_OUT" \
    "$OUT/aligned.apk"

echo ""
echo "=== 完成 ==="
ls -lh "$APK_OUT"
