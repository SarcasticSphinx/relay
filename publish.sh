#!/bin/zsh
# Makes a draft release on GitHub from the current commit, which must be on main and have passed the tests. Needs gh.
set -e
cd "${0:A:h}"
VERSION=$(tests/versions.sh) TAG=v$VERSION COMMIT=$(git rev-parse HEAD)
# Pictures and videos for the store that are not in Git yet are fine; the apps don't use them.
[[ -z $(git status --porcelain | grep -v "^?? \(promo\|store\)/") ]] || { echo "There are changes that aren't committed"; exit 1 }
git fetch -q origin main
[[ $COMMIT == $(git rev-parse origin/main) ]] || { echo "This isn't what is on GitHub's main branch"; exit 1 }
if gh release view $TAG >/dev/null 2>&1; then echo "$TAG exists already"; exit 1; fi
# Updates only install over older versions if they are signed with the same keys, so new ones must not be made by accident.
for key in android/relay.keystore android/signing.password mac/signing.keychain-db mac/signing.password; do [[ -f $key ]] || { echo "$key is missing"; exit 1 }; done
RUN=$(gh run list --workflow tests.yml --commit $COMMIT --status success --limit 1 --json databaseId --jq '.[0].databaseId // empty')
[[ -n $RUN ]] || { echo "The tests of this commit haven't passed on GitHub"; exit 1 }
./release.sh
rm -f "Relay/Relay for Windows.exe" # GitHub's is the one that was tested on Windows
gh run download $RUN --name windows-installer --dir Relay
# GitHub shows spaces in file names as dots.
cd Relay; for f in *\ *(N); do mv "$f" "${f// /-}"; done
shasum -a 256 *.(apk|dmg|exe|pdf) > SHA256SUMS.txt
PAGE=https://github.com/SarcasticSphinx/relay
mkdir -p ../build
{
  cat <<N
Relay is a pair of apps: **one for your phone, and one for your computer.** Get both.

| | Your device | Download | Needs |
|---|---|---|---|
| **1** | Android phone | [**Relay-for-Android.apk**]($PAGE/releases/download/$TAG/Relay-for-Android.apk) | Android 14 or later |
| **2** | Mac | [**Relay-for-Mac.dmg**]($PAGE/releases/download/$TAG/Relay-for-Mac.dmg) | macOS 14 or later, Apple silicon or Intel |
| | *or* Windows PC | [**Relay-for-Windows.exe**]($PAGE/releases/download/$TAG/Relay-for-Windows.exe) | Windows 10 or 11, 64-bit |

### Setting up
1. **Computer:** on a Mac, open the DMG and drag Relay onto Applications. On a PC, open the EXE. The first time, both warn because Relay isn’t
   registered with Apple or Microsoft. On a Mac, click **Open Anyway** in System Settings > Privacy & Security. On a PC, click **More info**, then
   **Run anyway**.
2. **Phone:** install the APK with a cable, because Android is likely to refuse it otherwise. Then turn Relay on under Accessibility.
3. **Pair:** open Relay on both, and confirm that both show the same six digits.

[**Relay-Guide.pdf**]($PAGE/releases/download/$TAG/Relay-Guide.pdf) shows every step with pictures. The [README]($PAGE#set-up) has them, too.

**Already using Relay?** Install the new versions over the old ones, on the phone and on the computer. They stay paired.

**Coming from Relay 2.8 or older?** On the phone, newer versions count as a different app, so they can’t update the old one:
1. Uninstall the old Relay from the phone, then install this one and turn it on under Accessibility.
2. Install the new version over the old one on the computer.
3. Pair the two again.

## What’s new
N
  awk -v v="## $VERSION " 'index($0, "## ") == 1 { on = index($0, v) == 1; next } on' ../CHANGELOG.md
  cat <<N

---
“Source code” below is only for developers. \`SHA256SUMS.txt\` lets you [check a download]($PAGE/blob/$TAG/SECURITY.md#checking-a-download).
N
# GitHub shows every line break in these notes, so sentences that go on in the next line are joined.
} | perl -0pe 's/(?<=\S)\n {2,}(?![\s]|[*-] )/ /g' > ../build/notes.md
gh release create $TAG --draft --target $COMMIT --title "Relay $VERSION for Android, Mac and Windows" --notes-file ../build/notes.md \
  "Relay-for-Android.apk#Android phone: Relay-for-Android.apk" "Relay-for-Mac.dmg#Mac: Relay-for-Mac.dmg" \
  "Relay-for-Windows.exe#Windows PC: Relay-for-Windows.exe" "Relay-Guide.pdf#Setup guide with pictures: Relay-Guide.pdf" \
  "SHA256SUMS.txt#Checksums: SHA256SUMS.txt"
