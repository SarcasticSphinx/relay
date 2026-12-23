# Relay with Windows: the test

Shows whether a Windows PC can hold Relay's Bluetooth connection. Both sides use Relay's real protocol, and the phone runs the real Relay's
own code. The test has Bluetooth numbers of its own, so the real Relay and its pairing are left alone.

`./build.sh` makes `build/RelayTest.exe`, and `phone/build.sh` makes `build/RelayTest.apk`.

## Steps
1. Put `RelayTest.exe` on the PC, for example with a USB stick, and `RelayTest.apk` on the phone.
2. Turn on Bluetooth on both. They do not need to be paired in Windows's settings.
3. Open **Relay Test** on the phone, allow Nearby devices, and keep it open.
4. Open `RelayTest.exe`. Windows warns about it because it is not signed: **More info**, then **Run anyway**.
5. Compare the codes. On the PC type `y` and Enter, on the phone tap **Same code**.
6. Phone to PC: copy text, open Relay Test, tap **Send what I copied**, paste on the PC.
7. PC to phone: copy text, press Enter in the window, paste on the phone.
8. Tap **Speed test**.
9. Turn Bluetooth on the phone off and on again, and open Relay Test. It should connect again without a code.

`relay-test-log.txt` next to the program has the times and any errors, but never the copied text.

If Windows blocks the program without **Run anyway**, Smart App Control is on. Leave it on: the test then has to be built on the PC or signed.
