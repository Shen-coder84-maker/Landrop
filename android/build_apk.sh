#!/usr/bin/env bash
# LanDrop Android 构建脚本（不依赖 Gradle：aapt2 -> javac -> d8 -> zipalign -> apksigner）
set -euo pipefail

HERE="$(cd "$(dirname "$0")" && pwd)"
cd "$HERE"

TC="D:/workbuddy/2026-12-13-20-35-53/_toolchain"
JDK="$TC/jdk/jdk-17.0.21.1+2"
SDK="$TC/sdk"
BT="$SDK/build-tools/34.0.0"
ANDROID_JAR="$SDK/platforms/android-34/android.jar"

export JAVA_HOME="$(cygpath -w "$JDK" 2>/dev/null || echo "$JDK")"
export PATH="$JDK/bin:$PATH"

AAPT2="$BT/aapt2.exe"
D8="$BT/d8.bat"
ZIPALIGN="$BT/zipalign.exe"
APKSIGNER="$BT/apksigner.bat"

OUT="$HERE/../dist"
BUILD="$HERE/build"
rm -rf "$BUILD"
mkdir -p "$BUILD/gen" "$BUILD/classes" "$BUILD/dex" "$OUT"

echo "== 1/6 编译资源 =="
"$AAPT2" compile --dir res -o "$BUILD/res.zip"

echo "== 2/6 链接资源与清单 =="
"$AAPT2" link \
  -o "$BUILD/base.apk" \
  -I "$ANDROID_JAR" \
  --manifest AndroidManifest.xml \
  -R "$BUILD/res.zip" \
  --java "$BUILD/gen" \
  --min-sdk-version 21 \
  --target-sdk-version 34 \
  --version-code 3 \
  --version-name 1.2 \
  --auto-add-overlay

echo "== 3/6 编译 Java =="
set +e
"$JDK/bin/javac.exe" -J-Duser.language=en -encoding UTF-8 -nowarn -source 8 -target 8 \
  -bootclasspath "$ANDROID_JAR" \
  -d "$BUILD/classes" \
  "$BUILD/gen/com/landrop/app/R.java" \
  src/com/landrop/app/*.java > "$BUILD/javac.log" 2>&1
JRC=$?
set -e
grep -vE "^Note:|bootstrap class path" "$BUILD/javac.log" || true
if [ $JRC -ne 0 ]; then echo "!! Java 编译失败，终止构建"; exit 1; fi

echo "== 4/6 转 dex =="
"$D8" --lib "$ANDROID_JAR" --release --min-api 21 \
  --output "$BUILD/dex" $(find "$BUILD/classes" -name "*.class")

echo "== 5/6 打包 dex =="
python - "$BUILD/base.apk" "$BUILD/dex/classes.dex" <<'PY'
import shutil, sys, zipfile
apk, dex = sys.argv[1], sys.argv[2]
tmp = apk + ".tmp"
with zipfile.ZipFile(apk) as zin, zipfile.ZipFile(tmp, "w", zipfile.ZIP_DEFLATED) as zout:
    for item in zin.infolist():
        data = zin.read(item.filename)
        zout.writestr(item, data)
    zout.write(dex, "classes.dex")
shutil.move(tmp, apk)
print("classes.dex 已写入")
PY

echo "== 检查 dex 主类 =="
python - "$BUILD/dex/classes.dex" <<'PY2'
import sys, subprocess
out = subprocess.run([r"D:/workbuddy/2026-12-13-20-35-53/_toolchain/sdk/build-tools/34.0.0/dexdump.exe", "-f", sys.argv[1]],
                     capture_output=True, text=True, errors="replace").stdout
need = ["Lcom/landrop/app/MainActivity;", "Lcom/landrop/app/Net;", "Lcom/landrop/app/Save;", "Lcom/landrop/app/HttpServer;"]
missing = [n for n in need if n not in out]
if missing:
    print("!! dex 缺少关键类:", missing)
    sys.exit(1)
print("关键类齐全:", ", ".join(need))
PY2

echo "== 6/6 对齐并签名 =="
"$ZIPALIGN" -f -p 4 "$BUILD/base.apk" "$BUILD/aligned.apk"

KS="$HERE/landrop.jks"
if [ ! -f "$KS" ]; then
  "$JDK/bin/keytool.exe" -genkeypair -v -keystore "$KS" -alias landrop -keyalg RSA -keysize 2048 \
    -validity 36500 -storepass landrop123 -keypass landrop123 \
    -dname "CN=LanDrop, OU=LanDrop, O=LanDrop, L=CN, C=CN" >/dev/null 2>&1
  echo "已生成签名证书"
fi

"$APKSIGNER" sign --ks "$KS" --ks-pass pass:landrop123 --key-pass pass:landrop123 \
  --ks-key-alias landrop --out "$OUT/LanDrop.apk" "$BUILD/aligned.apk"

"$APKSIGNER" verify --print-certs "$OUT/LanDrop.apk" | head -4
ls -la "$OUT/LanDrop.apk"
echo "APK 构建完成 -> $OUT/LanDrop.apk"
