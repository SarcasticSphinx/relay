# Relay

[![Tests](https://github.com/SarcasticSphinx/relay/actions/workflows/tests.yml/badge.svg)](https://github.com/SarcasticSphinx/relay/actions/workflows/tests.yml)
[![Release](https://img.shields.io/github/v/release/SarcasticSphinx/relay)](https://github.com/SarcasticSphinx/relay/releases/latest)

Copy on your computer and paste on your Android phone, or the other way around. Relay runs quietly on both and connects them directly, without
an account or a server. It works with Macs and Windows PCs.

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/images/mac-dark.png">
  <img src="docs/images/mac-light.png" width="320" alt="Relay’s panel on the Mac: the connected phone with its battery level, buttons for ringing it and Downloads, a button for sending files, and switches for screenshots, receiving and opening at login">
</picture>

**[Download the latest version](https://github.com/SarcasticSphinx/relay/releases/latest)** ·
[Specifications](docs/SPECIFICATIONS.md) · [Changelog](CHANGELOG.md) · [Protocol](PROTOCOL.md) · [Contributing](CONTRIBUTING.md) ·
[Security](SECURITY.md)

## What it does

- **Clipboard:** text, over Bluetooth. In both directions, or only the one you choose in the Android app. Screenshots too, if
  you turn that on: in the Android app for the phone’s, in Relay’s window for the computer’s.
- **Files:** choose Share > Relay on either device, or drop a file on Relay’s icon in the menu bar (Mac) or its window (Windows), and pick where it goes. Your own devices
  have nothing to accept. Relay takes the fastest way there is: your Wi-Fi, a direct connection between the two when they share none, or
  Bluetooth. Files arrive in Downloads, and carry on by themselves if the connection drops.
- **Other phones and Macs:** both lists also show other people’s devices with Relay nearby. Both compare a code, and the receiver
  accepts, once or always.
- **Login codes:** from text messages and WhatsApp to the Mac’s clipboard, if you turn that on.
- **Phone:** see its battery level on the Mac, and make it ring, unless you turn that off.
- **Hungry Void:** a ring around the phone’s camera that opens between the clock and the battery, if you turn it on. It
  shows login codes, the Clock app’s timer, what Spotify plays, files on their way, Google Maps’ directions, deliveries
  and rides (Pathao, Uber, foodpanda and Foodi), the flashlight while it is on, and for a moment charging, earbuds
  that connect, and a link, phone number or address you copied, on the phone or the Mac. You choose which of these.
  - A tap opens it, and holding the camera shows a card. On Spotify’s, a tap on the bar moves the song, the heart likes
    it, and the cover or the name opens it. On the flashlight’s, a slider sets how bright it is.
  - What is new shows itself for a moment; then what matters most stays: codes and a timer that has ended, directions,
    the timer, deliveries, files, the flashlight, music. A swipe to the right along the top bar goes to the next one and
    past the last hides them all; one to the left goes back.
  - For 8 seconds, a tap on the button of a copied link opens it, of a number the dialer (it never calls by itself), and of
    an address the way there in Google Maps. For a minute, a tap on the camera brings the button back if nothing else is
    showing. In what you copy on the phone, it also finds them inside a longer message. Relay recognizes these on the
    phone itself, and leaves all other text alone. It reads a copy from Android’s own preview of it, so Android’s “Relay pasted from
    your clipboard” only appears for text of 500 characters or more, or when that preview does not show the text.
  - It finds the camera by itself, in the middle or in a corner, from what the phone says about it and a small list of phones. Beside a camera in
    a corner there is no room, so there it opens into the free part of the top bar. Where a phone says something wrong, you can align
    the ring by hand in its settings.
  - Directions stay out beside the camera until they end or you close them. While Android itself shows their arrow next to
    the clock, Relay only shows how far it is.
  - Timers need Google’s Clock on Android 17. For timers, music, directions and deliveries, Relay reads the
    notifications of only those apps and WhatsApp. The ring can move with the music; Android asks for the microphone
    permission for that, but Relay never listens to the microphone.

On Windows, Relay does the same from its icon at the right end of the taskbar: drop files on its window, or right-click them and choose Send
with Relay (on Windows 11 under Show more options). A phone stays paired with one computer at a time, a Mac or a PC. Phones that aren’t yours need the same Wi-Fi as the PC, because Windows has no way for apps to exchange files
with them over Bluetooth alone; your own phone doesn’t need any.

Everything is encrypted with keys that only the two devices have. [PROTOCOL.md](PROTOCOL.md) describes how.

## What you need

A Mac with macOS 14 or later and an Android phone with Android 14 or later. Relay was made and tested on a Pixel 8a with Android 17
and an Apple silicon Mac. Copying from the phone relies on Android’s own “copied” pop-up, so other brands may not work. Where the camera
is was checked against what is published about some 400 phones, but only seen on that Pixel.

The Windows app needs a 64-bit PC with Windows 10 or 11 and Bluetooth.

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

`publish.sh` turns this into a draft release on GitHub; see [CONTRIBUTING.md](CONTRIBUTING.md#releasing).

Run the tests, in which the Mac’s real protocol code talks to the phone’s:

```bash
tests/run.sh
```

### The Windows app

You need [Go](https://go.dev) 1.26 or later, and [NSIS](https://nsis.sourceforge.io) for the installer. On Windows (`winget install GoLang.Go NSIS.NSIS`):

```powershell
powershell -ExecutionPolicy Bypass -File windows\build.ps1
```

On a Mac (`brew install go makensis`), run `windows/build.sh`; `release.sh` does that too when both are there. This makes
`windows/build/Relay for Windows.exe`. It isn’t signed, so Windows warns about an unknown publisher when it is opened.

`windows\test.ps1` runs the PC’s real code against the phone’s. It also needs a JDK.

## Folders

- `mac/`: the Mac app, in Swift
- `android/`: the Android app, in Java, without Gradle or libraries
- `windows/`: the Windows app, in Go
- `windows-test/`: the first try-out of Bluetooth on Windows, which the app has replaced
- `guide/`: the setup guide and the illustrations that all apps share
- `tests/`: the tests
- `docs/`: the specifications and pictures
