#!/bin/bash
# Build, sign and (optionally) install Hjem. Usage: ./build.sh [install]
set -e
cd "$(dirname "$0")"
SDK=$HOME/Android/Sdk; BT=$SDK/build-tools/34.0.0; JAR=$SDK/platforms/android-34/android.jar
VER=${VER:-$(date +%y%m%d%H)}
rm -rf build; mkdir -p build/gen build/classes build/dex
$BT/aapt2 compile --dir res -o build/res.zip
$BT/aapt2 link -o build/base.apk -I $JAR --manifest AndroidManifest.xml --java build/gen \
  --min-sdk-version 26 --target-sdk-version 29 --version-code $VER --version-name 1.0.$VER build/res.zip
# Stop on compile errors: never build/install an APK with missing classes (that broke the TV's home once)
if ! javac -nowarn -source 11 -target 11 -classpath $JAR -d build/classes $(find src build/gen -name '*.java') > build/javac.log 2>&1; then
  grep -v "^warning\|bootstrap" build/javac.log; echo "COMPILE FAILED - nothing built or installed"; exit 1
fi
$BT/d8 --lib $JAR --min-api 26 --output build/dex $(find build/classes -name '*.class')
cp build/base.apk build/unsigned.apk; (cd build/dex && zip -q ../unsigned.apk classes.dex)
$BT/zipalign -f 4 build/unsigned.apk build/aligned.apk
[ -f hjem.keystore ] || keytool -genkeypair -keystore hjem.keystore -storepass hjemhjem -keypass hjemhjem \
  -alias hjem -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=Hjem" >/dev/null 2>&1
$BT/apksigner sign --ks hjem.keystore --ks-pass pass:hjemhjem --out Hjem.apk build/aligned.apk
echo "Built $(pwd)/Hjem.apk"
if [ "$1" = install ]; then
  # Was Hjem on screen? Then bring it back after the update (else the TV falls back to Sony's TV app).
  WAS_HOME=$(adb -s ${TV:-192.168.50.82:5555} shell dumpsys activity activities | grep -m1 ResumedActivity | grep -c local.tv.hjem || true)
  # Updating Hjem kills its screensaver; if the TV has been idle past its timeout it then goes to sleep. Remember and restore.
  WAS_DREAMING=$(adb -s ${TV:-192.168.50.82:5555} shell dumpsys power | grep -c 'mWakefulness=Dreaming' || true)
  adb -s ${TV:-192.168.50.82:5555} install -r Hjem.apk
  adb -s ${TV:-192.168.50.82:5555} shell pm grant local.tv.hjem android.permission.DUMP || true  # hold-to-repeat volume
  adb -s ${TV:-192.168.50.82:5555} shell pm grant local.tv.hjem android.permission.WRITE_SECURE_SETTINGS || true  # Wi-Fi volume with HDMI
  # an update unbinds the settings-button service: switch it off and on again
  adb -s ${TV:-192.168.50.82:5555} shell settings put secure enabled_accessibility_services '""'
  sleep 1
  adb -s ${TV:-192.168.50.82:5555} shell settings put secure enabled_accessibility_services local.tv.hjem/local.tv.hjem.KeyService
  adb -s ${TV:-192.168.50.82:5555} shell settings put secure accessibility_enabled 1
  if [ "$WAS_DREAMING" = 1 ]; then
    sleep 2; adb -s ${TV:-192.168.50.82:5555} shell input keyevent WAKEUP
    adb -s ${TV:-192.168.50.82:5555} shell am start -n com.android.systemui/.Somnambulator >/dev/null  # screensaver back on
  elif [ "$WAS_HOME" = 1 ]; then sleep 2; adb -s ${TV:-192.168.50.82:5555} shell input keyevent HOME; fi
fi
