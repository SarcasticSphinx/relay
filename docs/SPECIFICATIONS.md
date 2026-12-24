# Specifications

How the devices talk to each other is described in [PROTOCOL.md](../PROTOCOL.md).

## What each app needs

| | Android | Mac | Windows |
|---|---|---|---|
| System | Android 14 or later | macOS 14 or later | Windows 10 or 11, 64-bit |
| Processor | any | Apple silicon or Intel | x64 |
| Bluetooth | Low Energy | Low Energy | Low Energy |
| Also needed | Accessibility turned on for Relay | | WebView2, which Windows 11 has |
| Written in | Java, without libraries | Swift | Go |
| Made and tested on | Pixel 8a, Android 17 | Apple silicon | one PC |

Other phones, Intel Macs and other PCs should work, but have not been tried. Copying from the phone relies on Android’s own “copied”
pop-up, which some brands change.

## What works where

| | Mac | Windows |
|---|---|---|
| Copy text in both directions | yes | yes |
| Send new screenshots and copied pictures to the phone | yes, once turned on | yes, once turned on |
| Send and receive files with your own phone | yes | yes |
| Files without a shared Wi-Fi, your own phone | yes | yes |
| Files to and from other people’s phones | yes | only on the same Wi-Fi |
| Login codes from the phone | yes | yes |
| See the battery, ring the phone | yes | yes |

A phone is paired with one computer at a time.

## Limits

| | |
|---|---|
| Copied text | up to 1 MiB per message |
| Copied pictures | up to 4 MiB compressed, 5.5 megapixels |
| Files | no limit of its own; 200 MiB of storage always stays free |
| A copy made while apart | is sent if it is less than an hour old |
| A login code made while apart | is sent if it is less than 5 minutes old |
| A lost transfer | carries on by itself until nothing has moved for 2 minutes |

## Security

- Pairing: P-256 key exchange, with a 6-digit code compared on both devices.
- Everything afterwards: AES-256-GCM, with new keys for each connection.
- Files: a random key of their own, sent over the encrypted connection.
- No account, no server, no analytics.

## Use of the phone

Measured on a Pixel 8a in December 2026: about 30 MB of memory, 0.1% of one processor core at rest, and about 0.3% of the
battery’s use.
