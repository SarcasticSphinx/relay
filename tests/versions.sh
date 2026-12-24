#!/bin/zsh
# All apps share one version, and the changelog describes it. Prints it.
set -e
cd "${0:A:h}/.."
v() { sed -nE "s/.*$2.*/\1/p" $1 | head -1 }
MAC=$(v mac/Info.plist 'ShortVersionString<\/key><string>([0-9.]+)'); SHARE=$(v mac/Share/Info.plist 'ShortVersionString<\/key><string>([0-9.]+)')
ANDROID=$(v android/AndroidManifest.xml 'versionName="([0-9.]+)"')
[[ -n $MAC && $MAC == $SHARE && $MAC == $ANDROID ]] || { echo "FAIL versions differ: Mac $MAC, Share $SHARE, Android $ANDROID" >&2; exit 1 }
[[ $(v mac/Info.plist 'CFBundleVersion<\/key><string>([0-9]+)') == $(v android/AndroidManifest.xml 'versionCode="([0-9]+)"') ]] || { echo "FAIL build numbers differ" >&2; exit 1 }
grep -q "^## $MAC " CHANGELOG.md || { echo "FAIL CHANGELOG.md says nothing about $MAC" >&2; exit 1 }
echo $MAC
