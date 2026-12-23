#!/bin/zsh
# Builds mac/build/Relay.app
set -e
cd "${0:A:h}"
APP=build/Relay.app
rm -rf build
mkdir -p "$APP/Contents/MacOS" "$APP/Contents/Resources"
# One app for both kinds of Mac.
for arch in arm64 x86_64; do
  swiftc -O -swift-version 5 -target $arch-apple-macos14.0 Sources/*.swift -o build/Relay-$arch &
done
wait
lipo -create build/Relay-arm64 build/Relay-x86_64 -output "$APP/Contents/MacOS/Relay"
strip -x "$APP/Contents/MacOS/Relay"
rm build/Relay-*
cp ../guide/scenes.txt ../guide/steps.txt "$APP/Contents/Resources/"
cp Info.plist "$APP/Contents/"
cp Resources/AppIcon.icns "$APP/Contents/Resources/"
./signing.sh
K="$PWD/signing.keychain-db"
security unlock-keychain -p "$(cat signing.password)" "$K"
ID=$(security find-certificate -c "Relay Signing" -Z "$K" | awk '/SHA-1/ {print $3}')
codesign --force --timestamp=none --keychain "$K" --sign "$ID" "$APP"
security lock-keychain "$K"
echo "Built $APP"
