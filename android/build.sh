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
$BT/d8 --release --min-api 31 --lib $JAR --output $OUT $OUT/classes/dev/relayapp/*.class
(cd $OUT && zip -q -j base.apk classes.dex)
$BT/zipalign -f 4 $OUT/base.apk $OUT/aligned.apk
# relay.keystore says that an app is this Relay, on GitHub as on Google Play. upload.keystore only tells Google who sends it. Both are made
# once, with a password of their own.
[[ -f signing.password ]] || (umask 077; openssl rand -hex 24 > signing.password)
for key in relay upload; do
  [[ -f $key.keystore ]] || (umask 077; keytool -genkeypair -keystore $key.keystore -storetype PKCS12 -storepass:file signing.password -alias $key \
    -keyalg RSA -keysize 4096 -validity 10000 -dname "CN=Relay" 2>/dev/null)
done
$BT/apksigner sign --ks relay.keystore --ks-pass file:signing.password --out $OUT/Relay.apk $OUT/aligned.apk
echo "Built android/$OUT/Relay.apk"

# What Google Play takes is a bundle, from which it makes the app for each phone. Needs Google's bundletool in android-sdk/bundletool.
BUNDLETOOL=(../android-sdk/bundletool/bundletool-all-*.jar(N))
if [[ $1 == play && -n $BUNDLETOOL ]]; then
  B=$OUT/bundle; mkdir -p $B/base/{manifest,dex}
  $BT/aapt2 link --proto-format -A $OUT/assets -I $JAR --manifest $MANIFEST -o $B/proto.apk $OUT/res.zip
  unzip -q $B/proto.apk -d $B/base
  mv $B/base/AndroidManifest.xml $B/base/manifest/
  cp $OUT/classes.dex $B/base/dex/
  (cd $B/base && zip -q -r ../base.zip .)
  java -jar $BUNDLETOOL[1] build-bundle --modules=$B/base.zip --output=$OUT/Relay.aab 2>/dev/null
  jarsigner -keystore upload.keystore -storepass:file signing.password $OUT/Relay.aab upload > /dev/null
  echo "Built android/$OUT/Relay.aab"
fi
