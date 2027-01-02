<div align="center">

<img src="docs/images/logo.svg" width="96" alt="Relay’s logo">

# Relay

**Your phone and your laptop, fused.**<br>
What you start on one is ready on the other, and what matters right now shows up around your phone’s camera.<br>
Directly between the two, without an account or a server.

[![Tests](https://github.com/SarcasticSphinx/relay/actions/workflows/tests.yml/badge.svg?branch=main)](https://github.com/SarcasticSphinx/relay/actions/workflows/tests.yml)
[![Release](https://img.shields.io/github/v/release/SarcasticSphinx/relay?color=1f5eff)](https://github.com/SarcasticSphinx/relay/releases/latest)

[Download](#download) · [Set up](#set-up) · [What it does](#what-it-does) · [How it connects](#how-it-connects) · [Building](#building)

</div>

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/images/apps-dark.png">
  <img src="docs/images/apps-light.png" alt="Relay on a Mac, on an Android phone and on Windows">
</picture>

## Download

Relay is a pair of apps: **one for your phone, and one for your computer.** Get both.

| | Your device | Download | Needs |
|---|---|---|---|
| **1** | Android phone | [**Relay-for-Android.apk**](https://github.com/SarcasticSphinx/relay/releases/latest/download/Relay-for-Android.apk) | Android 14 or later |
| **2** | Mac | [**Relay-for-Mac.dmg**](https://github.com/SarcasticSphinx/relay/releases/latest/download/Relay-for-Mac.dmg) | macOS 14 or later |
| | *or* Windows PC | [**Relay-for-Windows.exe**](https://github.com/SarcasticSphinx/relay/releases/latest/download/Relay-for-Windows.exe) | Windows 10 or 11, 64-bit |

Both need Bluetooth. [**Relay-Guide.pdf**](https://github.com/SarcasticSphinx/relay/releases/latest/download/Relay-Guide.pdf) shows every
step with pictures. Every version is under [Releases](https://github.com/SarcasticSphinx/relay/releases).

## Set up

<table>
<tr>
<td width="25%" align="center" valign="top"><img src="docs/images/step-drag.png" width="100%" alt="Dragging Relay onto Applications"><br><b>1. Computer</b><br>Install Relay and open it</td>
<td width="25%" align="center" valign="top"><img src="docs/images/step-cable.png" width="100%" alt="A phone connected to a computer with a cable"><br><b>2. Phone</b><br>Install the APK with a cable</td>
<td width="25%" align="center" valign="top"><img src="docs/images/step-access.png" width="100%" alt="Relay turned on under Accessibility"><br><b>3. Access</b><br>Turn Relay on under Accessibility</td>
<td width="25%" align="center" valign="top"><img src="docs/images/step-code.png" width="100%" alt="The same six digits on both"><br><b>4. Pair</b><br>Compare the code on both</td>
</tr>
</table>

**1. On the computer**
- **Mac:** open the DMG and drag Relay onto Applications. If macOS blocks it the first time, go to System Settings > Privacy & Security
  and click **Open Anyway**. Relay’s icon is then in the menu bar.
- **Windows:** open the EXE. If Windows warns about an unknown publisher, click **More info**, then **Run anyway**. Relay’s icon is then at
  the right end of the taskbar.

They warn because Relay isn’t registered with Apple or Microsoft. You can [check your download](SECURITY.md#checking-a-download).

**2. On the phone**

Relay isn’t on Google Play, and Android is likely to refuse the APK if you open it on the phone. Installing with a cable is the tested way:
1. In Settings > About phone, tap **Build number** seven times. Then turn on **USB debugging** in System > Developer options.
2. Connect the phone to the computer and allow it on the phone.
3. Get Google’s [Platform Tools](https://developer.android.com/tools/releases/platform-tools), open a terminal in their folder and run
   `./adb install`, followed by a space and the path of the APK. On Windows, it’s `.\adb install`.
4. Turn USB debugging off again.

**3. Give Relay access**

Open Relay on the phone, tap **Allow**, then **Open Accessibility**. Read how Relay uses Accessibility, tap **I agree**, and turn Relay on. If Android says
the setting is restricted, go to Settings > Apps > Relay, tap **⋮** and choose **Allow restricted settings**.

**4. Pair them**

Keep Relay open on both. The same six digits appear. Confirm on each one, and you’re done: they reconnect by themselves from now on.

## What it does

| Feature | What you get |
|---|---|
| **Clipboard** | Copy on one, paste on the other. Both ways, or only the one you choose. |
| **Files** | Choose Share > Relay on the phone or the Mac, or Send with Relay on Windows. Or drop files on Relay’s icon (Mac) or its window (Windows). They arrive in Downloads, and carry on by themselves if the connection drops. |
| **Screenshots** | Every new one is ready to paste on the other device, if you turn that on. |
| **Login codes** | From text messages and WhatsApp to the computer’s clipboard, if you turn that on. |
| **Your phone** | See its battery level on the computer, and make it ring. |
| **Other people** | Send files to phones and computers nearby that have Relay. Both compare a code, and the receiver accepts. |

A phone stays paired with one computer at a time. Between a PC and phones that aren’t yours, files need the same Wi-Fi. The
[specifications](docs/SPECIFICATIONS.md) list what works where, and all limits.

### Hungry Void

A ring around the phone’s camera that opens between the clock and the battery when there is something to see. You choose what it shows.

<img src="docs/images/hungry-void.png" alt="The ring showing a login code, directions, a delivery, a copied phone number, charging and the flashlight">

It also shows the Clock app’s timer, what Spotify plays, files on their way, earbuds that connect, and links and addresses you copied.

<details>
<summary><b>How to use it</b></summary>

- A tap opens it, and holding the camera shows a card. On Spotify’s, a tap on the bar moves the song, the heart likes it, and the cover
  or the name opens it. On the flashlight’s, a slider sets how bright it is.
- What is new shows itself for a moment; then what matters most stays: codes and a timer that has ended, directions, the timer, deliveries,
  files, the flashlight, music. A swipe to the right along the top bar goes to the next one and past the last hides them all; one to the
  left goes back.
- For 8 seconds, a tap on the button of a copied link opens it, of a number the dialer (it never calls by itself), and of an address the
  way there in Google Maps. For a minute, a tap on the camera brings the button back if nothing else is showing.
- Relay recognizes links, numbers and addresses on the phone itself, and leaves all other text alone. It reads a copy from Android’s own
  preview, so “Relay pasted from your clipboard” only appears for text of 500 characters or more, or when that preview does not show it.
- It finds the camera by itself, in the middle or in a corner. Where a phone says something wrong, you can align the ring by hand.
- Directions stay beside the camera until they end or you close them. While Android itself shows their arrow next to the clock, Relay
  only shows how far it is.
- Deliveries and rides work with Pathao, Uber, foodpanda and Foodi, and timers with Google’s Clock on Android 17. For timers, music, directions
  and deliveries, Relay reads the notifications of only those apps and WhatsApp.
- The ring can move with the music. It offers that the first time Spotify plays. Android asks for the microphone permission for that, but this doesn’t use the microphone.

</details>

### Keyless

Speak instead of typing, in any app on the phone: tap the small ring under your keyboard, speak, and tap it again. Or hold it while you speak.
Your words go straight into the text field, and the ring around the camera moves with your voice.

It works on the Mac as well, with the Mac’s own microphone and no phone: hold the right Option key and speak, or press it once to start and once
to stop. Escape stops without typing. The line around the camera moves with your voice; on a screen without a camera, Relay’s icon does.

<details>
<summary><b>How to use it</b></summary>

- It understands Bangla and English and notices by itself which one you speak, sentence by sentence.
- It can write Bangla in English letters the way people chat, and you choose the spelling: korchi or korsi, hoise or hoyeche, amar or amr.
- English words in a Bangla sentence are written in English: “vai meeting ta ki cancel hoise?”
- It sets question marks. Say “number one … number two …” for a numbered list, or “new line”, in Bangla or English.
- Stop to think, and the same sentence goes on. It does so as well if you stopped Keyless and speak again in the same place within two minutes.
- It leaves out “um” and words that slip out twice, as in “I, I think”, and keeps what is said twice on purpose, as in “aste aste”.
- Put a word right soon after speaking, and Keyless learns how you say it. From then on it listens for which of both you say, so “Granola” is
  right and “granular” stays where you say that. If it isn’t sure yet, it asks you to put the word right once more. You can put several right at
  once. Two words that sound the same can still be mixed up.
- It also learns the names you use, and finds them by their sound.
- Save your email, phone number, name and address under “Your details”, or anything else you type often. Say “my email” on its own, and it is typed.
- All of it happens on the device you speak to. What you say is never saved or sent. The sound stays in memory for about two minutes at most, to
  learn from the words you put right and to go on with the same sentence. Keyless needs language packs of about 380 MB, downloaded once (100 MB on
  phones that are less fast).
- It is off until you turn it on, needs Android 13 and a 64-bit phone, and never shows in password fields.
- On the Mac, turn it on in Relay’s panel, where you can also choose another key. macOS asks for the microphone.
- To have your words typed on the Mac, choose the apps for it: with macOS 27.3 or newer, pick “Choose Apps” when macOS asks. Relay doesn’t need “Override
  System Protections”. In all other apps, or when no text field is in use, your words are copied, and
  you paste them with ⌘V.
- It leaves out voices that are much quieter than yours, such as someone across the room. Someone close by who is as loud as you is still heard. You can
  turn this off in Keyless’s settings.
- Words that don’t get into a text field are copied, without a message, and you can paste them.
- On the Mac it never presses Return, so it can’t send a message or run a command, and makes no new lines or lists. “Your details” are on the phone only.

It is built on open work by others, listed in [android/keyless/NOTICE.md](android/keyless/NOTICE.md).

</details>

## How it connects

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/images/how-dark.png">
  <img src="docs/images/how-light.png" alt="Text, login codes and screenshots go over Bluetooth. Files go over your Wi-Fi or a direct connection between the two.">
</picture>

Everything is encrypted with keys that only your two devices have. [PROTOCOL.md](PROTOCOL.md) describes how, and
[SECURITY.md](SECURITY.md) how to report a problem.

## Good to know

Relay was made and tested on a Pixel 8a with Android 17, an Apple silicon Mac and one Windows PC. Copying from the phone relies on
Android’s own “copied” pop-up, so other brands may not work. Where the camera is was checked against what is published about some 400
phones, but only seen on that Pixel.

## Building

<details>
<summary><b>Build all three apps and run the tests</b></summary>

You need Xcode’s command line tools, a JDK (17 or later) and Python 3. Put these parts of the Android SDK in `android-sdk/`:

| Folder | Contents |
|---|---|
| `android-sdk/platform` | the platform, with `android.jar` |
| `android-sdk/build-tools` | `aapt2`, `d8`, `zipalign`, `apksigner` |
| `android-sdk/platform-tools` | `adb` |

```bash
./release.sh
```

`android/build.sh play` builds the edition for Google Play, and its upload file if Google’s
[bundletool](https://github.com/google/bundletool/releases) is in `android-sdk/bundletool/`. [`store/`](store) has its texts and pictures.

`release.sh` fills `Relay/` with the Mac app, the Android app and an illustrated setup guide as a PDF. The first build creates signing
keys for both apps. Keep them, because updates must be signed with the same ones, and never publish them.

`publish.sh` turns this into a draft release on GitHub; see [CONTRIBUTING.md](CONTRIBUTING.md#releasing).

Run the tests, in which the Mac’s real protocol code talks to the phone’s:

```bash
tests/run.sh
```

**The Windows app**

You need [Go](https://go.dev) 1.26 or later, and [NSIS](https://nsis.sourceforge.io) for the installer. On Windows (`winget install GoLang.Go NSIS.NSIS`):

```powershell
powershell -ExecutionPolicy Bypass -File windows\build.ps1
```

On a Mac (`brew install go makensis`), run `windows/build.sh`; `release.sh` does that too when both are there. This makes
`windows/build/Relay for Windows.exe`. It isn’t signed, so Windows warns about an unknown publisher when it is opened.

`windows\test.ps1` runs the PC’s real code against the phone’s. It also needs a JDK.

</details>

| Folder | What is in it |
|---|---|
| [`android/`](android) | The Android app, in Java, without Gradle or libraries |
| [`mac/`](mac) | The Mac app, in Swift |
| [`windows/`](windows) | The Windows app, in Go |
| [`windows-test/`](windows-test) | The first try-out of Bluetooth on Windows, which the app has replaced |
| [`website/`](website) | The website, made with Next.js. `npm install`, then `npm run dev` |
| [`guide/`](guide) | The setup guide, and the drawings that all apps share |
| [`tests/`](tests) | The tests |
| [`docs/`](docs) | The specifications and pictures |

[Changelog](CHANGELOG.md) · [Contributing](CONTRIBUTING.md) · [Security](SECURITY.md) · [Privacy](PRIVACY.md) · [Protocol](PROTOCOL.md)
