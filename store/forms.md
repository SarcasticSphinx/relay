# Answers for Play Console

Read each one before sending it: the account’s owner is responsible for them. They describe the edition that `android/build.sh play` makes.

## App access
Some of it is restricted: all features need the computer app and a second device.
> Relay needs a free companion app on a Mac (macOS 14+) or a PC (Windows 10/11): https://github.com/SarcasticSphinx/relay/releases/latest. There is no account or password.
> 1. Install and open Relay on the computer, with Bluetooth on. Its pairing window opens.
> 2. On the phone, open Relay and tap Allow, then Open Accessibility. Read "How Relay uses Accessibility", tap "I agree" and turn Relay on.
> 3. Go back to Relay. The same six digits appear on both devices. Confirm on both.
> 4. Copy text on one device and paste it on the other.
> 5. For Hungry Void without a computer action: turn it on in Relay, then turn on the flashlight. A ring appears around the camera.

## Ads
No.

## Content rating
Utility. No to violence, sexuality, language, drugs and gambling. Users can send files to people nearby who accept them, after both compare a code. There is no public content, chat or profile. The location isn’t shared.

## Target audience
18 and over. Not designed for children.

## Data safety
- Does the app collect or share any of the required user data types? **No.**
- Why: there is no server. What goes to the user’s own computer is end-to-end encrypted, which Google doesn’t count as collecting. The rest stays on the phone. Files go to other people only when the user sends them, which isn’t counted as sharing.
- Look at this one again if Google asks: while it can be found, the phone tells devices nearby its name and a random number, so that people can send it files.

## Accessibility service
- Is it an accessibility tool? **No.**
- Purpose: app functionality.
- Does it collect or share personal or sensitive data through it? Answer **yes** and choose **Other user-generated content** (under App activity), because copied text goes to the user’s own computer.
  The screen in the app has to name the same type and say “collects”: Google rejected 2.8.2 on 31 December 2026 because it did not.
> Relay connects a phone and the user’s own computer. The AccessibilityService API is used to (1) collect the text the user copies in any app (other user-generated content) and send it to the paired computer, so that it can be pasted there, even when Relay is closed; (2) show Relay’s own controls over other apps: a ring around the front camera, cards for files, and a screen to stop the phone ringing; (3) see where the status bar icons are and which app is in front, so that the ring covers nothing; and (4) type a login code into an empty field after the user taps a button. Copied text goes only to the computer the user paired, end-to-end encrypted. Nothing else that is seen on the screen is stored or sent. The service never acts by itself beyond these fixed rules.

**The video** (`videos/accessibility.mp4`; both videos go to Google Drive, “Anyone with the link”, Viewer) shows, in one go:
1. Open Relay for the first time and allow nearby devices.
2. Tap Open Accessibility. Show all of "How Relay uses Accessibility".
3. Tap Not now, to show that nothing is turned on.
4. Tap Open Accessibility again, tap I agree, and turn Relay on in Android’s settings.
5. Pair, copy text on the phone and paste it on the computer.
6. Turn on Hungry Void and the flashlight, to show the ring.

## Foreground service: connected device
> While a file goes between the phone and the computer the user paired, or one nearby that the user accepted, a notification shows the progress and a Cancel button. Without it, Android could cut the transfer off when the screen turns off. The user starts every transfer. The service ends with it.

The video (`videos/connected-device.mp4`): open Relay for the first time, allow nearby devices and pair with the computer in the app, as Google asks; then send a file from the computer, show the notification with its progress, turn the screen off and on, and show the file in Downloads.

## The rest
Not a government, news, health or financial app. No advertising ID.
