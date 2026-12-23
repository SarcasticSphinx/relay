# Relay

Copy on your Mac and paste on your Android phone, or the other way around. Relay runs quietly on both and connects them directly, without
an account or a server.

- **Clipboard:** text and screenshots, over Bluetooth. In both directions, or only the one you choose in the Android app.
- **Files:** choose Share > Relay on either device, or drop a file on Relay’s menu bar icon, and pick where it goes. Your own devices
  have nothing to accept. Relay takes the fastest way there is: your Wi-Fi, a direct connection between the two when they share none, or
  Bluetooth. Files arrive in Downloads, and carry on by themselves if the connection drops.
- **Other phones and Macs:** both lists also show other people’s devices with Relay nearby. Both compare a code, and the receiver
  accepts, once or always.
- **Login codes:** from text messages and WhatsApp to the Mac’s clipboard, if you turn that on.
- **Phone:** see its battery level on the Mac, and make it ring, unless you turn that off.
- **Hungry Void:** a ring around the phone’s camera. It shows the newest login code, the Clock app’s timer, what Spotify plays or a file on its way, between the clock and the
  battery, if you turn that on. A tap opens it, holding the camera shows a card (on Spotify’s, a tap on the cover or the name opens the song), a swipe to the right along the top bar hides it, and one to the left brings it back. Codes stay for 30 seconds and files for a minute at most; paused music waits inside the camera for a tap. You choose which of these it shows. Timers need
  Google’s Clock on Android 17. The ring can move with the music; Android asks for the microphone permission for that, but Relay never listens
  to the microphone.

Everything is encrypted with keys that only the two devices have. [PROTOCOL.md](PROTOCOL.md) describes how.

## What you need

A Mac with macOS 14 or later and an Android phone with Android 14 or later. Relay was made and tested on a Pixel 8a with Android 17
and an Apple silicon Mac. Copying from the phone relies on Android’s own “copied” pop-up, so other brands may not work.

## Building

You need Xcode’s command line tools, a JDK (17 or later) and Python 3. Put these parts of the Android SDK in `android-sdk/`:

| Folder | Contents |
|---|---|
| `android-sdk/platform` | the platform, with `android.jar` |
| `android-sdk/build-tools` | `aapt2`, `d8`, `zipalign`, `apksigner` |
| `android-sdk/platform-tools` | `adb` |

```bash
./release.sh
```

This fills `Relay/` with the Mac app, the Android app and an illustrated setup guide as a PDF. The first build creates signing
keys for both apps. Keep them, because updates must be signed with the same ones, and never publish them.

Run the tests, in which the Mac’s real protocol code talks to the phone’s:

```bash
tests/run.sh
```

## Folders

- `mac/`: the Mac app, in Swift
- `android/`: the Android app, in Java, without Gradle or libraries
- `guide/`: the setup guide and the illustrations that both apps share
- `tests/`: the tests
