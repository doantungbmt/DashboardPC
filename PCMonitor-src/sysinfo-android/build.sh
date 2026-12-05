#!/usr/bin/env bash
# Build APK khong can Gradle/Android Studio. Tren Ubuntu can:
#   sudo apt install openjdk-17-jdk aapt dalvik-exchange apksigner zipalign android-sdk-platform-23
set -e
cd "$(dirname "$0")"
ANDROID_JAR=${ANDROID_JAR:-/usr/lib/android-sdk/platforms/android-23/android.jar}
DX=${DX:-/usr/lib/android-sdk/build-tools/debian/dx}
OUT=build
rm -rf $OUT && mkdir -p $OUT/gen $OUT/classes

echo "[1/5] aapt: tao R.java + dong goi resource"
aapt package -f -m -J $OUT/gen -M AndroidManifest.xml -S res -I "$ANDROID_JAR" -F $OUT/app.unaligned.apk

echo "[2/5] javac"
javac -nowarn -source 8 -target 8 -encoding UTF-8 -Xlint:-options \
      -bootclasspath "$ANDROID_JAR" -d $OUT/classes \
      $(find src $OUT/gen -name '*.java')

echo "[3/5] dx -> classes.dex"
"$DX" --dex --min-sdk-version=14 --output=$OUT/classes.dex $OUT/classes

echo "[4/5] them classes.dex + zipalign"
(cd $OUT && aapt add -f app.unaligned.apk classes.dex >/dev/null)
zipalign -f 4 $OUT/app.unaligned.apk $OUT/app.aligned.apk

echo "[5/5] ky APK"
KS=${KS:-debug.keystore}
if [ ! -f "$KS" ]; then
  keytool -genkeypair -keystore "$KS" -storepass android -keypass android -alias debug \
          -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=PC Monitor" >/dev/null 2>&1
fi
apksigner sign --ks "$KS" --ks-pass pass:android --key-pass pass:android \
          --min-sdk-version 14 --out PCMonitor.apk $OUT/app.aligned.apk
apksigner verify --min-sdk-version 14 PCMonitor.apk && echo "OK -> $(pwd)/PCMonitor.apk"
