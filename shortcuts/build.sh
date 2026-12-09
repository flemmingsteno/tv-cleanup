#!/bin/bash
# Build a banner-shortcut APK that just opens another app.
# Usage: ./build.sh <pkg-suffix> "<Label>" <target.package> <banner.png> [install]
set -e
cd "$(dirname "$0")"
SUF=$1; LABEL=$2; TARGET=$3; BANNER=$4
SDK=$HOME/Android/Sdk; BT=$SDK/build-tools/34.0.0; JAR=$SDK/platforms/android-34/android.jar
PKG=local.tv.shortcut.$SUF; W=build/$SUF; OUT=Shortcut-$SUF.apk
rm -rf $W; mkdir -p $W/res/drawable-nodpi $W/res/values $W/src/local/tv/shortcut/$SUF $W/gen $W/classes $W/dex
cp "$BANNER" $W/res/drawable-nodpi/banner.png
cat > $W/res/values/strings.xml <<X
<resources><string name="app_name">$LABEL</string>
<style name="Invisible" parent="@android:style/Theme.DeviceDefault.NoActionBar">
<item name="android:windowIsTranslucent">true</item><item name="android:windowBackground">@android:color/transparent</item>
<item name="android:windowAnimationStyle">@null</item><item name="android:windowNoDisplay">true</item></style></resources>
X
cat > $W/AndroidManifest.xml <<X
<?xml version="1.0" encoding="utf-8"?>
<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="$PKG">
  <uses-feature android:name="android.software.leanback" android:required="false"/>
  <uses-feature android:name="android.hardware.touchscreen" android:required="false"/>
  <queries><package android:name="$TARGET"/></queries>
  <application android:label="@string/app_name" android:icon="@drawable/banner" android:banner="@drawable/banner" android:allowBackup="false">
    <activity android:name=".Go" android:exported="true" android:theme="@style/Invisible" android:excludeFromRecents="true" android:noHistory="true">
      <intent-filter><action android:name="android.intent.action.MAIN"/>
        <category android:name="android.intent.category.LAUNCHER"/><category android:name="android.intent.category.LEANBACK_LAUNCHER"/></intent-filter>
    </activity>
  </application>
</manifest>
X
cat > $W/src/local/tv/shortcut/$SUF/Go.java <<X
package $PKG;
import android.app.Activity; import android.content.Intent; import android.os.Bundle; import android.content.pm.PackageManager;
/** Opens $TARGET and gets out of the way. */
public class Go extends Activity {
  @Override protected void onCreate(Bundle b) {
    super.onCreate(b);
    PackageManager pm = getPackageManager();
    Intent i = pm.getLeanbackLaunchIntentForPackage("$TARGET");
    if (i == null) i = pm.getLaunchIntentForPackage("$TARGET");
    if (i != null) { i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK); startActivity(i); }
    finish(); overridePendingTransition(0, 0);
  }
}
X
$BT/aapt2 compile --dir $W/res -o $W/res.zip
$BT/aapt2 link -o $W/base.apk -I $JAR --manifest $W/AndroidManifest.xml --java $W/gen --min-sdk-version 26 --target-sdk-version 31 --version-code $(( $(date +%s) / 60 )) --version-name 1.$(( $(date +%s) / 60 )) $W/res.zip
javac -nowarn -source 11 -target 11 -classpath $JAR -d $W/classes $(find $W/src $W/gen -name '*.java') 2>&1 | grep -v "^warning\|bootstrap" || true
$BT/d8 --lib $JAR --min-api 26 --output $W/dex $(find $W/classes -name '*.class')
cp $W/base.apk $W/unsigned.apk; (cd $W/dex && zip -q ../unsigned.apk classes.dex)
$BT/zipalign -f 4 $W/unsigned.apk $W/aligned.apk
KS=../quickpanel/quickpanel.keystore
$BT/apksigner sign --ks $KS --ks-pass pass:quickpanel --out $OUT $W/aligned.apk
echo "Built $(pwd)/$OUT"
[ "$5" = install ] && adb -s ${TV:-192.168.1.100:5555} install -r --no-incremental $OUT | tail -1
