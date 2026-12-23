# Relay protocol v1

The phone advertises a Bluetooth LE service. The Mac scans for it, connects, writes to `RX` and is notified on `TX`.
No internet, server or account is involved. Only files use the shared network, directly between the two.

- Service `7B1E0001-5C0A-4B7E-9D43-C11BB21D6E01`, RX `...0002-...`, TX `...0003-...`
- Packet: 1 flags byte (1 = first, 2 = last) + data. Packets join into one message of at most 1 MiB.

## Pairing (once)
1. Mac → phone `01 | SHA256(macPub | macNonce)`
2. Phone → Mac `02 | phonePub | phoneNonce` (only while its pairing screen is open, otherwise `05`)
3. Mac → phone `03 | macPub | macNonce`
4. Both show a 6-digit code made from all four values. The user confirms they match on both devices.
5. Key = HKDF(ECDH P-256 secret). The commitment in step 1 stops a device in the middle from forcing equal codes.

## Each connection
Both sides send `10 | version | nonce`. Two fresh AES-256-GCM keys (one per direction) come from the pairing key and both
nonces. Messages are `20 | counter | ciphertext`; a wrong counter or failed check ends the session.

Sealed content:
- `01` hello, `02 | id | age in ms | UTF-8 text` a copy, `03 | id` copy received
- `04 | id | age in ms | code` login code (phone → Mac), `05 | id` code received
- `06 | battery % | flags` (1 = charging, 2 = ringing) phone status, `07 | 1 or 0` start or stop ringing (Mac → phone)
- `08 | 1 or 0` be findable (phone → Mac): the Mac advertises `7B1E0004-...` for up to 2 minutes so Android can link them
- `09 | UTF-8 name` the sender's device name, sent on connecting
- `0A | id | age in ms | size` a copied picture follows, then `0B | id | bytes` its next part (at most 16 KiB), in order.
  When all bytes are there, the receiver answers `03 | id`.

- `0C | id | size (8) | key (32) | UTF-8 name` a file is offered (either way), `0D | id | port (2) | addresses` where the Mac
  listens for it, as IPv4 addresses with commas
- `0E | id | result` 1 = saved, 2 = failed or cancelled, 3 = no direct connection, 4 = the phone is locked, 5 = not enough space, 6 = cancelled on the phone
- `0F | id | bytes` the next part of a file that goes over Bluetooth

Pictures are compressed files of at most 4 MiB: WebP from the phone, HEIC from the Mac, scaled to at most 5.5 megapixels and
without the original's metadata. Parts let other messages pass in between. A newer copy on either device stops an unfinished
picture, and one that was cut off by a lost connection is sent again from the start. The Mac ends every message with a
write that the phone confirms; the packets before it are unconfirmed writes, which are much faster.

The most recent copy wins. A copy made while apart is sent on reconnecting if it is less than an hour old,
a login code if it is less than 5 minutes old. Only the code itself is sent, never the rest of the text message.

## Files
Files are saved in Downloads without asking, because only the paired device can offer one. Every file has a random id and key,
which travel in the sealed offer above. The Mac always listens, on a port of its own for each file, and the phone connects,
whichever way the file goes.

From the file's key come three values with HKDF (salt = id): `token`, `data` and `done`.
1. The phone sends `token` (32 bytes). The Mac drops every connection that does not start with it.
2. The sender sends blocks of `length (4) | ciphertext`, AES-256-GCM with `data` and a counter. Inside is `1 or 0 | bytes`, at most
   128 KiB, where 1 marks the last block. A wrong total size counts as a failure.
3. The receiver saves the file and sends `done` (32 bytes). Only then does the sender report success.

The phone tries the Mac's addresses over Wi-Fi for 2.5 seconds each. If none answers, a file of up to 3 MiB goes over Bluetooth in
`0F` parts, and a larger one is not sent. A file from the Mac waits while the phone is locked. Names are cleaned of path
characters, a taken name gets a number, and 200 MiB of storage always stays free. An interrupted file is deleted and is
not sent again by itself.
