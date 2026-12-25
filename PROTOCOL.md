# Relay protocol v1

The phone advertises a Bluetooth LE service. The Mac scans for it, connects, writes to `RX` and is notified on `TX`.
No internet, server or account is involved. Files go directly between the two over the fastest way there is: a network they share, one the
phone makes for them, or Bluetooth.

A Windows PC takes the Mac's part and does everything as described for it, except the last section: Windows has no public way to
open an L2CAP channel.

- Service `7B1E0001-5C0A-4B7E-9D43-C11BB21D6E01`, RX `...0002-...`, TX `...0003-...`. An empty service `...0008-...` follows it, so that it is
  never the last one: macOS takes the last one for changed when another is added.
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
- `0E | id | result` 1 = saved, 2 = failed or cancelled, 3 = no direct connection, 4 = the phone is locked, 5 = not enough space, 6 = cancelled by
  the user, 7 = the phone is receiving something else and starts this one afterwards
- `0F | id | bytes` the next part of a file that goes over Bluetooth, only from Relay 2.8 and older
- `10 | id | 1` make a network for this file (Mac → phone), `10 | 0 0 0 0 0` it is no longer needed
- `11 | id | result` the phone's answer: 0 = made, followed by `name | newline | password`, 1 = not permitted, 2 = Wi-Fi is off, 3 = failed,
  4 = the phone's hotspot is on

Pictures are compressed files of at most 4 MiB: WebP from the phone, HEIC from the Mac, scaled to at most 5.5 megapixels and
without the original's metadata. Parts let other messages pass in between. A newer copy on either device stops an unfinished
picture, and one that was cut off by a lost connection is sent again from the start. The Mac ends every message with a
write that the phone confirms; the packets before it are unconfirmed writes, which are much faster.

The most recent copy wins. A copy made while apart is sent on reconnecting if it is less than an hour old,
a login code if it is less than 5 minutes old. Only the code itself is sent, never the rest of the text message.

## Files
Files are saved in Downloads without asking, because only the paired device can offer one. Every file has a random id and key,
which travel in the sealed offer above. The Mac always listens, on a port of its own for each file, and the phone connects,
whichever way the file goes. A connection that is lost, or on which nothing moves for 10 seconds, is made again and carries on
where it stopped. That goes on until nothing has moved for 2 minutes.

A file of 24 MiB or more goes from the phone to the Mac in 3 parts at once, each over its own connection; any other is one part. All
parts but the last are equally long and whole blocks of 128 KiB.

Every connection starts the same way. `HMAC x` uses the key HKDF(file key, salt = id, info = `relay file x`).
1. Phone → Mac `nonce (8) | part (1) | parts (1) | offset (8) | HMAC hello`. The Mac drops every connection that does not start with
   this. The offset is how much of the part a receiving phone has. With 128 added to `parts`, the receiver says how far it is, see 4. A Mac
   with an older Relay hangs up then, and the phone tries again without it.
2. Mac → phone `offset (8) | HMAC reply`, over the nonce and the offset where both go on.
3. The sender sends blocks of `length (4) | ciphertext`, AES-256-GCM with a counter. Inside is `1 or 0 | bytes`, at most 128 KiB, where 1
   marks the last block of the part. Blocks start at 16 KiB and grow while the connection is fast. A wrong size counts as a failure.
4. The receiver answers with `done` (32 bytes) once it has the part, and for the last part only after saving the file. Only then
   does the sender report success. If the phone asked for it in step 1, `2` comes before `done`, and until then the receiver sends
   `1 | bytes of this part it has (8)`, at most every 50 ms. The sender shows that, and nothing else depends on it.

The keys for steps 3 and 4 are HKDF(file key, salt = id | nonce | part) with `relay file data` and `relay file done`, so every connection
has its own.

While the connection is lost the Mac sends `0D` again every few seconds, because its address may have changed. The receiver of a
file also sends `0E | id | 1` over Bluetooth, in case the last answer was lost.

The phone tries the Mac's addresses over Wi-Fi for 2.5 seconds each. If none answers, it says so (`0E | id | 3`). The Mac
then asks for a network, see below, and says `0D` again once it is in it. Without one, the file is not sent, and both say what their
user can do. Files never go over Bluetooth, which is far too slow for them; Relay 2.8 and older did that with `0F`, and is still
understood. When a connection that was there does not come back within some 9
seconds, the Mac asks for a network, too, and the file carries on there. A file from the Mac waits while the phone is locked. Names are cleaned of path
characters, a taken name gets a number, and 200 MiB of storage always stays free. An unfinished file is deleted.

## A network of the phone's own
The phone makes a Wi-Fi Direct group and owns it, at 5 GHz if it can. To the Mac it is an ordinary WPA2 network, `DIRECT-xx-Relay`, with a
random password that only ever travels encrypted. Android always uses 192.168.49.x for it, but macOS takes over two
seconds to get such an address. It has an IPv6 one (`fe80:...`) at once, so as soon as anybody in the network answers to that, the Mac gives
it as its address. The Mac drops connections from any other kind of IPv6 address. The phone keeps its own Wi-Fi connection, but the Mac
leaves its usual network for as long as it takes. 6 seconds after the last file the Mac leaves and forgets the network, returns to its
usual one, and tells the phone to end it. The phone also ends it by itself after 30 seconds without files. Android lets an app make a
network only with permission for the precise location and with location turned on. A hotspot is never touched.

## Files between devices that are not paired
A phone can send to any Mac with Relay close by, and a Mac to any phone. Whoever sends makes the connection, and the
receiver's user accepts first.

### To a Mac
A Mac announces `_relay-share._tcp` on its local network, unless its user turns that off. The text record has `id`, a random number that
lets a phone recognize the Mac again, and `p`, the start of SHA256(`relay nearby paired` | pairing key), by which its own phone leaves it
out of the list of other Macs.

The phone connects to the announced port. Messages are `length (2) | bytes`, at most 2048.
1. Phone → Mac `RLY1 | key id (8) | SHA256(phonePub | phoneNonce)`; the key id is zero for a Mac that is new to the phone
2. Mac → phone `known (1) | macPub | macNonce (16)`
3. Phone → Mac `phonePub | phoneNonce (16)`

Key = HKDF(ECDH P-256 secret, followed by the kept key if the Mac knows it; salt = phoneNonce | macNonce; `relay nearby v1`). From here on
everything is AES-256-GCM with one key per direction (`phone to mac`, `mac to phone`) and counters.

4. Phone → Mac `count (2) | total size (8) | phone's name`
5. Unless the phone is known, both show a 6-digit code made from both public keys and both nonces. The Mac's user accepts or
   declines, and the phone's user confirms the code. As in pairing, the commitment in step 1 stops a device in the middle.
6. Mac → phone 1 = accepted, 2 = accepted, now and always, 3 = declined, 4 = not enough space, 5 = busy
7. Phone → Mac `id (4) | size (8) | key (32) | name` for every file, and the Mac answers with the port where it takes them, one after the
   other, exactly as above. The Mac takes no more than the size it was told in step 4.

After 2, both keep HKDF(key, salt as above, `relay nearby keep`). The key id is the start of SHA256(`relay nearby id` | that key). The connection
stays open while files move, and `0` from either side means that its user stopped them. The Mac hears at most 4 phones at a time,
shows one question at a time for up to a minute, and after a no ignores that address for half a minute.

### To a phone
A phone announces `_relay-phone._tcp` while it is unlocked, unless its user turns that off. Its `id` works like the Mac's. Its `p` is the
start of SHA256(`relay nearby paired phone` | pairing key), so that nobody else can tell which phone and Mac belong together. It only
listens to devices on its own network.

The Mac connects, and everything is as above with the roles changed:
1. Mac → phone `RLP1 | key id (8) | SHA256(macPub | macNonce)`
2. Phone → Mac `known (1) | phonePub | phoneNonce (16)`
3. Mac → phone `macPub | macNonce (16)`

The names in the key and the code are `relay nearby to phone v1` and `relay nearby to phone code v1`, and the salt is macNonce | phoneNonce.

4. Mac → phone `count (2) | total size (8) | Mac's name`
5. Unless the Mac is known, both show the code. The phone's user accepts or declines, and the Mac's user confirms the code.
6. Phone → Mac 1 to 5 as above, or 6 = the phone is locked
7. Mac → phone `id (4) | size (8) | key (32) | name` for every file, then the port where it hands them out

The Mac listens for the files here, too, so the phone connects to that port at the address the Mac came from and fetches them one
after the other. On the first connection the phone says `1 | id` when a file is safe, in case the Mac missed the end of the file's own
connection, and `2` when it could not save one. `0` from either side means that its user stopped them.

The phone's limits are the same as the Mac's. A file from the paired Mac comes before a question about another one.

### Without a shared network
Not on Windows.

For 10 minutes after its user has opened Relay, a device can also be found over Bluetooth: a Mac advertises `7B1E0006-...`, a phone
`7B1E0005-...`, only while it is unlocked. Both follow the same setting as above. A phone always has its service
and refuses to be read the rest of the time, because adding or removing it makes its own Mac hang up. The service has one value to read, `7B1E0007-...`:
`version 1 | channel (2) | id (8) | paired (8) | name`. The channel is an L2CAP one without Bluetooth's own encryption, because everything that
matters on it is encrypted already. `id` and `paired` are those announced on a network, and `paired` is zero for a device that has no partner.
A phone also advertises the first 4 bytes of `paired` as manufacturer data with the number 0xFFFF, so that its own Mac does not connect a
second time.

The sender opens the channel. On it, several connections share the way: `number (1) | length (2) | bytes`, at most 4096, where length 0 ends
a connection. Number 0 is the talk above, `RLY1` or `RLP1`, and ends all others with it. The last two steps change:

7. After the names of the files, the phone makes a network with a new password and says `result | name | newline | password`, with the results of
   `11` above. The Mac joins it and answers `port (2) | addresses`, its own there, or none if there is no network or it could not join.

With an address, the files go over that network. Without one, nothing is sent, and both sides say what their
user can do. Relay 2.8 and older then opens a further connection on the channel for each one it needs, with the next number each time
(after 255 comes 1). When several start at once, their first bytes may arrive in another order. The Mac leads them to the port it named,
and to no other.
