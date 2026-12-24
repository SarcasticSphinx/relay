#!/bin/zsh
# Builds android/build/Relay.apk using the tools in android-sdk (no Gradle or Android Studio needed).
# `build.sh play` builds android/build/play/Relay.apk instead, the edition for Google Play.
set -e
cd "${0:A:h}"
BT=../android-sdk/build-tools; JAR=../android-sdk/platform/android.jar
# Each edition leaves the other one alone.
if [[ $1 == play ]]; then
  OUT=build/play; MANIFEST=$OUT/AndroidManifest.xml
  rm -rf $OUT; mkdir -p $OUT
  python3 play.py AndroidManifest.xml $MANIFEST
else
  OUT=build; MANIFEST=AndroidManifest.xml
  mkdir -p $OUT; find $OUT -mindepth 1 -maxdepth 1 ! -name play -exec rm -rf {} +
fi
mkdir -p $OUT/gen $OUT/classes $OUT/assets
cp ../guide/scenes.txt ../guide/steps.txt $OUT/assets/
$BT/aapt2 compile --dir res -o $OUT/res.zip
$BT/aapt2 link -A $OUT/assets -I $JAR --manifest $MANIFEST --java $OUT/gen -o $OUT/base.apk $OUT/res.zip
javac -nowarn -Xlint:-options -source 17 -target 17 -classpath $JAR -d $OUT/classes src/dev/relayapp/*.java $OUT/gen/dev/relayapp/*.java
$BT/d8 --release --min-api 34 --lib $JAR --output $OUT $OUT/classes/dev/relayapp/*.class
(cd $OUT && zip -q -j base.apk classes.dex)
$BT/zipalign -f 4 $OUT/base.apk $OUT/aligned.apk
[ -f signing.keystore ] || keytool -genkeypair -keystore signing.keystore -storepass clipbridge -alias clipbridge \
  -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=ClipBridge" 2>/dev/null
$BT/apksigner sign --ks signing.keystore --ks-pass pass:clipbridge --out $OUT/Relay.apk $OUT/aligned.apk
echo "Built android/$OUT/Relay.apk"
