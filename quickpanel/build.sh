#!/bin/bash
# Build, sign and (optionally) install Quick Panel. Usage: ./build.sh [install]
set -e
cd "$(dirname "$0")"
SDK=$HOME/Android/Sdk; BT=$SDK/build-tools/34.0.0; JAR=$SDK/platforms/android-34/android.jar
VER=${VER:-$(date +%y%m%d%H)}
rm -rf build; mkdir -p build/gen build/classes build/dex
$BT/aapt2 compile --dir res -o build/res.zip
$BT/aapt2 link -o build/base.apk -I $JAR --manifest AndroidManifest.xml --java build/gen \
  --min-sdk-version 26 --target-sdk-version 31 --version-code $VER --version-name 1.0.$VER build/res.zip
javac -nowarn -source 11 -target 11 -classpath $JAR -d build/classes $(find src build/gen -name '*.java') 2>&1 | grep -v "^warning\|bootstrap" || true
$BT/d8 --lib $JAR --min-api 26 --output build/dex $(find build/classes -name '*.class')
cp build/base.apk build/unsigned.apk; (cd build/dex && zip -q ../unsigned.apk classes.dex)
$BT/zipalign -f 4 build/unsigned.apk build/aligned.apk
[ -f quickpanel.keystore ] || keytool -genkeypair -keystore quickpanel.keystore -storepass quickpanel -keypass quickpanel \
  -alias qp -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=Quick Panel" >/dev/null 2>&1
$BT/apksigner sign --ks quickpanel.keystore --ks-pass pass:quickpanel --out QuickPanel.apk build/aligned.apk
echo "Built $(pwd)/QuickPanel.apk"
if [ "$1" = install ]; then
  adb -s ${TV:-192.168.1.100:5555} install -r QuickPanel.apk
fi
