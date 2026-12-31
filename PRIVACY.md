# Relay’s privacy policy

*31 December 2026. This is about Relay for Android, Mac and Windows.*

**Relay has no server, no accounts, no ads and no analytics. What you copy and send goes straight from one of your devices to the other.
The people who make Relay never receive any of it.**

## What Relay handles, and why

| What | Why | Where it goes |
|---|---|---|
| Text and pictures you copy | To paste them on your other device | To the device you paired |
| Files you choose to send | To deliver them | To the device you chose. It saves them in Downloads. |
| Login codes in WhatsApp messages, if you turn that on | To paste them on your computer, and to show them around the camera | Only the code goes to your paired computer, never the message |
| Notifications of WhatsApp, Clock, Google Maps, Uber, Pathao, foodpanda and Foodi, and what Spotify plays, if you give notification access | To show timers, directions, deliveries and music around the camera | Nowhere. They stay on the phone. |
| The sound that is playing, if you allow the microphone | To move the lines around the camera with the music. Android requires the microphone permission for this. | Nowhere. Relay never listens to the microphone and records nothing. |
| The phone’s name, battery level and whether it is charging or ringing | To show them on your computer | To your paired computer |
| The device’s name and a random number | So that you and people nearby can find it to send files | To devices nearby over Bluetooth and on the same Wi-Fi. You can turn this off under Files. |

Relay sends whatever text you copy, except what an app marks as private. Not every app marks passwords. You can turn off copying in either
direction under Clipboard.

## Accessibility service on Android

Relay uses Android’s AccessibilityService API to collect the text you copy in any app and send it to the computer you paired, so that you can
paste it there. It does this even when Relay is closed or not in use. This text is user-generated content: messages, notes, links, addresses,
numbers and anything else you copy. It goes only to your paired computer, encrypted. If it is a link, number or address, Relay also offers to
open it on the phone.

Relay uses the same API to show things over other apps, and to fill in a login code when you tap the button for it. For that, it looks at which
app is open, where the icons at the top of the screen are, and whether a text field is empty. It doesn’t keep or send any of this.

Relay explains this in the app and asks for your agreement before you turn the service on.

## On Android 12

- Android 12 doesn’t show when something is copied. So Relay notices when you tap a button that says Copy or Cut, and then reads the
  text. It ignores other taps, and doesn’t keep or send them.
- To connect without shared Wi-Fi, Android 12 requires the location permission. Relay asks for it when you first send a file that way, and
  never finds out where you are.

## The version from GitHub

Relay for Android from GitHub can do two more things, both off until you turn them on:
- It finds login codes in text messages. Only the code goes to your paired computer.
- It sends new screenshots to your paired computer. It needs access to your photos for that, and looks only for new screenshots.

It also asks for the location permission to connect without shared Wi-Fi, because Android requires it there. Relay never finds out where you are.

## How it is protected

Everything between paired devices is encrypted with keys that only those two have. Files for other people are encrypted too, with keys that
the two devices agree on. [PROTOCOL.md](PROTOCOL.md) describes how.

## What is kept, and how to delete it

Relay keeps your settings, the key and name of the device you paired, and the keys of other devices that you chose to always accept. All of it
stays on your device. On Android, uninstalling Relay deletes it. Files you received stay in Downloads until you delete them.

## Other apps and services

When you tap a link, number or address, Relay opens it in another app, such as your browser, your phone app or Google Maps. That app’s own
privacy policy applies from there. If you download Relay from Google Play or GitHub, theirs apply to the download.

## Children

Relay isn’t made for children.

## Changes and questions

Changes to this policy appear on this page, and [its history](https://github.com/SarcasticSphinx/relay/commits/main/PRIVACY.md) shows all of
them. For questions, use the contact address on Relay’s page on Google Play, or [open an issue](https://github.com/SarcasticSphinx/relay/issues),
which everybody can read.
