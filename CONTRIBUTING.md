# Working on Relay

## Before you start
- For anything larger than a fix, open an issue first.
- The [README](README.md#building) says what you need for building.
- [PROTOCOL.md](PROTOCOL.md) is the reference for how the devices talk. A change there has to work with the version before it.

## Making a change
1. Make a branch from `main`.
2. Keep the wording and the look the same in all three apps. The colours and sizes come from the Android app.
3. The guide’s texts live in `guide/`. Copy `steps.txt` and `scenes.txt` to `windows/ui/` after changing them; a test checks this.
4. Run the tests: `tests/run.sh` for Android and the Mac, `windows\test.ps1` for Windows.
5. Add a line to [CHANGELOG.md](CHANGELOG.md) if people who use Relay will notice the change.
6. Open a pull request. GitHub runs the tests on a Mac and on Windows.

Never add signing keys (`signing.*`, `pairing.key`) or anything personal.

## Releasing
Only the keeper of the signing keys can do this, because updates must be signed with the same keys as before.

1. Raise the version in `mac/Info.plist`, `mac/Share/Info.plist` and `android/AndroidManifest.xml`. Windows takes it from the first one.
2. Describe the version in `CHANGELOG.md`.
3. When the tests on `main` have passed, run `./publish.sh`. It builds and signs the apps, takes the Windows installer that GitHub
   built from the same commit, and makes a draft release with checksums. Its notes begin with who needs which file, and end with this version’s part of the changelog.
4. Try the files from the draft, then publish it on GitHub.
