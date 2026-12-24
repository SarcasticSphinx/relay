#!/bin/zsh
# Builds everything someone needs to install Relay, into "Relay/".
set -e
cd "${0:A:h}"
jobs=()
android/build.sh & jobs+=$!
mac/build.sh & jobs+=$!
python3 guide/make-guide.py guide/guide.pdf & jobs+=$!
# The Windows app needs two more tools: brew install go makensis
WINDOWS=$(( $+commands[go] && $+commands[makensis] ))
if (( WINDOWS )); then windows/build.sh & jobs+=$!; fi
for job in $jobs; do wait $job; done
rm -rf Relay; mkdir Relay
cp android/build/Relay.apk "Relay/Relay for Android.apk"
mv guide/guide.pdf "Relay/Relay Guide.pdf"
if (( WINDOWS )); then cp "windows/build/Relay for Windows.exe" Relay/; fi
T=$(mktemp -d); mkdir $T/Relay
cp -R mac/build/Relay.app $T/Relay/; ln -s /Applications $T/Relay/Applications; cp "Relay/Relay Guide.pdf" $T/Relay/
hdiutil create -quiet -volname Relay -srcfolder $T/Relay -format UDZO "Relay/Relay for Mac.dmg"
rm -rf $T
ls -lh Relay
