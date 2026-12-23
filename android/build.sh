#!/bin/zsh
# Builds android/build/Relay.apk using the tools in android-sdk (no Gradle or Android Studio needed).
set -e
cd "${0:A:h}"
BT=../android-sdk/build-tools; JAR=../android-sdk/platform/android.jar
rm -rf build; mkdir -p build/gen build/classes build/assets
cp ../guide/scenes.txt ../guide/steps.txt build/assets/
$BT/aapt2 compile --dir res -o build/res.zip
$BT/aapt2 link -A build/assets -I $JAR --manifest AndroidManifest.xml --java build/gen -o build/base.apk build/res.zip
javac -nowarn -Xlint:-options -source 17 -target 17 -classpath $JAR -d build/classes src/dev/clipbridge/*.java build/gen/dev/clipbridge/*.java
$BT/d8 --release --min-api 34 --lib $JAR --output build build/classes/dev/clipbridge/*.class
(cd build && zip -q -j base.apk classes.dex)
$BT/zipalign -f 4 build/base.apk build/aligned.apk
[ -f signing.keystore ] || keytool -genkeypair -keystore signing.keystore -storepass clipbridge -alias clipbridge \
  -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=ClipBridge" 2>/dev/null
$BT/apksigner sign --ks signing.keystore --ks-pass pass:clipbridge --out build/Relay.apk build/aligned.apk
echo "Built android/build/Relay.apk"
