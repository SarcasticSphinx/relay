#!/bin/zsh
# Builds mac/build/Relay.app
set -e
cd "${0:A:h}"
APP=build/Relay.app
rm -rf build
SHARE="$APP/Contents/PlugIns/Share.appex"
mkdir -p {"$APP","$SHARE"}/Contents/{MacOS,Resources}
mkdir -p "$APP/Contents/Frameworks" "$APP/Contents/Resources/keyless"
# One app for both kinds of Mac.
for arch in arm64 x86_64; do
  swiftc -O -swift-version 5 -target $arch-apple-macos14.0 -I keyless -L keyless -Xlinker -rpath -Xlinker @executable_path/../Frameworks Sources/*.swift -o build/Relay-$arch &
  swiftc -O -swift-version 5 -target $arch-apple-macos14.0 -parse-as-library -application-extension -module-name Share \
    -Xlinker -e -Xlinker _NSExtensionMain Share/*.swift -o build/Share-$arch &
done
wait
lipo -create build/Relay-arm64 build/Relay-x86_64 -output "$APP/Contents/MacOS/Relay"
lipo -create build/Share-arm64 build/Share-x86_64 -output "$SHARE/Contents/MacOS/Share"
strip -x "$APP/Contents/MacOS/Relay" "$SHARE/Contents/MacOS/Share"
rm build/{Relay,Share}-*
cp ../guide/scenes.txt ../guide/steps.txt "$APP/Contents/Resources/"
cp Info.plist "$APP/Contents/"
# Keyless: what listens, and its lists of words.
cp keyless/libkeyless.dylib "$APP/Contents/Frameworks/"
cp ../android/keyless/lists/*.bin "$APP/Contents/Resources/keyless/"
cp Share/Info.plist "$SHARE/Contents/"
for a in "$APP" "$SHARE"; do cp Resources/AppIcon.icns "$a/Contents/Resources/"; done
./signing.sh
K="$PWD/signing.keychain-db"
security unlock-keychain -p "$(cat signing.password)" "$K"
ID=$(security find-certificate -c "Relay Signing" -Z "$K" | awk '/SHA-1/ {print $3}')
codesign --force --timestamp=none --keychain "$K" --sign "$ID" --entitlements Share/Share.entitlements "$SHARE"
codesign --force --timestamp=none --keychain "$K" --sign "$ID" "$APP/Contents/Frameworks/libkeyless.dylib"
codesign --force --timestamp=none --keychain "$K" --sign "$ID" "$APP"
security lock-keychain "$K"
echo "Built $APP"
