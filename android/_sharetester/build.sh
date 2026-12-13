#!/usr/bin/env bash
# 构建“模拟微信分享”的测试 APK（仅用于验证，不随产品交付）
set -euo pipefail
cd "$(dirname "$0")"

TC="D:/workbuddy/2026-12-13-20-35-53/_toolchain"
JDK="$TC/jdk/jdk-17.0.21.1+2"
SDK="$TC/sdk"
BT="$SDK/build-tools/34.0.0"
AJ="$SDK/platforms/android-34/android.jar"
B=build
rm -rf "$B"; mkdir -p "$B/classes" "$B/dex"

"$BT/aapt2.exe" link -o "$B/base.apk" -I "$AJ" \
  --manifest AndroidManifest.xml \
  --min-sdk-version 21 --target-sdk-version 34 --version-code 1 --version-name 1.0

"$JDK/bin/javac.exe" -J-Duser.language=en -encoding UTF-8 -nowarn -source 8 -target 8 \
  -bootclasspath "$AJ" -d "$B/classes" src/com/landrop/sendtest/*.java

"$BT/d8.bat" --lib "$AJ" --min-api 21 --output "$B/dex" $(find "$B/classes" -name "*.class")

python - "$B/base.apk" "$B/dex/classes.dex" <<'PY'
import shutil, sys, zipfile
apk, dex = sys.argv[1], sys.argv[2]
tmp = apk + ".tmp"
with zipfile.ZipFile(apk) as zin, zipfile.ZipFile(tmp, "w", zipfile.ZIP_DEFLATED) as zout:
    for item in zin.infolist():
        zout.writestr(item, zin.read(item.filename))
    zout.write(dex, "classes.dex")
shutil.move(tmp, apk)
PY

"$BT/zipalign.exe" -f -p 4 "$B/base.apk" "$B/aligned.apk"
"$BT/apksigner.bat" sign --ks "../../LanDrop/android/landrop.jks" --ks-pass pass:landrop123 \
  --key-pass pass:landrop123 --ks-key-alias landrop --out "$B/ShareTest.apk" "$B/aligned.apk"
ls -la "$B/ShareTest.apk"
echo "ShareTest 构建完成"
