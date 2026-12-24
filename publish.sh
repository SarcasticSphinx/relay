#!/bin/zsh
# Makes a draft release on GitHub from the current commit, which must be on main and have passed the tests. Needs gh.
set -e
cd "${0:A:h}"
VERSION=$(tests/versions.sh) TAG=v$VERSION COMMIT=$(git rev-parse HEAD)
[[ -z $(git status --porcelain) ]] || { echo "There are changes that aren't committed"; exit 1 }
git fetch -q origin main
[[ $COMMIT == $(git rev-parse origin/main) ]] || { echo "This isn't what is on GitHub's main branch"; exit 1 }
if gh release view $TAG >/dev/null 2>&1; then echo "$TAG exists already"; exit 1; fi
# Updates only install over older versions if they are signed with the same keys, so new ones must not be made by accident.
for key in android/signing.keystore mac/signing.keychain-db mac/signing.password; do [[ -f $key ]] || { echo "$key is missing"; exit 1 }; done
RUN=$(gh run list --workflow tests.yml --commit $COMMIT --status success --limit 1 --json databaseId --jq '.[0].databaseId // empty')
[[ -n $RUN ]] || { echo "The tests of this commit haven't passed on GitHub"; exit 1 }
./release.sh
rm -f "Relay/Relay for Windows.exe" # GitHub's is the one that was tested on Windows
gh run download $RUN --name windows-installer --dir Relay
# GitHub shows spaces in file names as dots.
cd Relay; for f in *\ *(N); do mv "$f" "${f// /-}"; done
shasum -a 256 *.(apk|dmg|exe|pdf) > SHA256SUMS.txt
awk -v v="## $VERSION " 'index($0, "## ") == 1 { on = index($0, v) == 1; next } on' ../CHANGELOG.md > ../build/notes.md
cat >> ../build/notes.md <<'N'

### Installing
| For | Download |
|---|---|
| Android 14 or later | `Relay-for-Android.apk` |
| macOS 14 or later | `Relay-for-Mac.dmg` |
| Windows 10 or 11 | `Relay-for-Windows.exe` |

The first time, macOS and Windows warn because Relay isn’t registered with Apple or Microsoft. `Relay-Guide.pdf` shows each step, and
`SHA256SUMS.txt` lets you check the downloads.
N
gh release create $TAG --draft --target $COMMIT --title "Relay $VERSION" --notes-file ../build/notes.md *
