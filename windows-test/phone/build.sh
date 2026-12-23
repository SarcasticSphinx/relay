#!/bin/zsh
# Builds build/RelayTest.apk from Relay's own Bluetooth and encryption code. Only the Bluetooth numbers differ, so that it and the real
# Relay can run side by side.
set -e
cd "${0:A:h}"
ROOT=../..; BT=$ROOT/android-sdk/build-tools; JAR=$ROOT/android-sdk/platform/android.jar; OUT=../build/phone; KEY=../build/test.keystore
rm -rf $OUT; mkdir -p $OUT/src $OUT/classes
cp src/dev/clipbridge/TestActivity.java $ROOT/android/src/dev/clipbridge/{Link,Frames,Crypto}.java $OUT/src/
sed 's/7B1E000\([123]\)-/7B1E010\1-/' $ROOT/android/src/dev/clipbridge/PhoneLink.java > $OUT/src/PhoneLink.java
[ $(grep -c '7B1E010[123]-' $OUT/src/PhoneLink.java) = 3 ]
$BT/aapt2 link -I $JAR --manifest AndroidManifest.xml --rename-manifest-package dev.clipbridge.test -o $OUT/base.apk
javac -nowarn -Xlint:-options -source 17 -target 17 -classpath $JAR -d $OUT/classes $OUT/src/*.java
$BT/d8 --release --min-api 34 --lib $JAR --output $OUT $OUT/classes/dev/clipbridge/*.class
(cd $OUT && zip -q -j base.apk classes.dex)
$BT/zipalign -f 4 $OUT/base.apk $OUT/aligned.apk
# A key of its own: the real Relay's is not for tests.
[ -f $KEY ] || keytool -genkeypair -keystore $KEY -storepass relaytest -alias test -keyalg RSA -keysize 2048 -validity 1000 -dname "CN=Relay Test" 2>/dev/null
$BT/apksigner sign --ks $KEY --ks-pass pass:relaytest --out ../build/RelayTest.apk $OUT/aligned.apk
echo "Built windows-test/build/RelayTest.apk"
