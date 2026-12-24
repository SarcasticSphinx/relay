package main

import (
	"bytes"
	"crypto/cipher"
	"crypto/ecdh"
	"crypto/rand"
	"encoding/binary"
	"errors"
	"time"
	"unicode/utf8"
)

// What messages are, and what is inside sealed ones. The phone takes this PC for a Mac: the protocol is the same.
const (
	pairCommit, pairPhone, pairReveal, pairReject = 1, 2, 3, 5
	kindHello, kindNotReady, kindSealed           = 0x10, 0x11, 0x20

	inAuth, inClip, inAck, inCode, inCodeAck = 1, 2, 3, 4, 5
	inStatus, inRing, inFindable, inName     = 6, 7, 8, 9
	inPicture, inPart                        = 10, 11
	inFile, inPlace, inFileResult            = 12, 13, 14
	inFilePart, inNetwork, inNetworkIs       = 15, 16, 17

	version    = 1
	maxAge     = time.Hour
	maxText    = 512 << 10
	maxPicture = 4 << 20
	// partBytes: pictures and files go in parts, so that other messages can pass in between.
	partBytes = 16 << 10
)

// linkHost is what the protocol needs from the program around it.
type linkHost interface {
	send(message []byte)
	applyClip(text string)
	// applyPicture gets a picture from the phone, as a compressed image file.
	applyPicture(picture []byte)
	pictureDelivered(bytes int, took time.Duration)
	// onFileMessage: something about a file being shared; see fileSharing.
	onFileMessage(kind byte, body []byte)
	applyCode(code string)
	// beFindable: the phone asks this PC to be visible to its device picker, or to stop.
	beFindable(on bool)
	deviceName() string
	phoneName(name string)
	phoneStatus(battery int, charging, ringing bool)
	pairingKey() []byte
	setPairingKey(key []byte)
	// showCode shows the 6 digits to compare.
	showCode(code string)
	pairingEnded(ok bool)
	// phoneNotReady: the phone did not start pairing or has not confirmed yet; try again shortly.
	phoneNotReady()
	// authenticationFailed: the saved key was not accepted.
	authenticationFailed()
	stateChanged()
}

// link is the computer's half of the protocol (see ../PROTOCOL.md). It starts every handshake. Used on the main thread.
type link struct {
	host   linkHost
	secure bool

	// Pairing in progress
	pairKey              *ecdh.PrivateKey
	pairNonce, candidate []byte
	// This PC's user confirmed, the phone's user has not yet.
	awaitingPhone bool

	// Current encrypted session
	helloNonce       []byte
	sending, opening cipher.AEAD
	sent, opened     uint64

	// Newest copy known to this device: a text or a picture
	lastText    string
	lastPicture []byte
	lastAt      time.Time
	clipID      uint32
	unsent      bool
	// The number of the newest copy, if it came from the phone.
	phoneClip   uint32
	fromPhone   bool
	codeAt      time.Time
	pictureAt   int // how much of the picture has been sent; -1 when none is on its way
	pictureFrom time.Time
	incoming    *incomingPicture
}

type incomingPicture struct {
	id   []byte
	at   time.Time
	size int
	data []byte
}

func newLink(h linkHost) *link { return &link{host: h, pictureAt: -1} }

// disconnected: the Bluetooth connection is gone. A copy that was not confirmed is kept and sent next time.
func (l *link) disconnected() {
	was := l.pairKey != nil
	l.endPairing()
	l.endSession()
	if was {
		l.host.pairingEnded(false)
	}
	l.host.stateChanged()
}

func (l *link) startPairing() {
	l.endSession()
	k, err := ecdh.P256().GenerateKey(rand.Reader)
	if err != nil {
		return
	}
	l.pairKey, l.pairNonce, l.candidate = k, random(16), nil
	l.host.send(join([]byte{pairCommit}, hash(k.PublicKey().Bytes(), l.pairNonce)))
}

func (l *link) confirmPairing(same bool) {
	key := l.candidate
	if key == nil {
		return
	}
	l.endPairing()
	if !same {
		l.host.send([]byte{pairReject})
		l.host.pairingEnded(false)
		return
	}
	l.host.setPairingKey(key)
	l.awaitingPhone = true
	l.startSession()
}

func (l *link) startSession() {
	if l.host.pairingKey() == nil {
		return
	}
	l.endSession()
	l.helloNonce = random(16)
	l.host.send(join([]byte{kindHello, version}, l.helloNonce))
}

func (l *link) localCopy(text string) {
	if text == "" || text == l.lastText || len(text) > maxText {
		return
	}
	l.newCopy(text, nil)
}

func (l *link) localPicture(picture []byte) {
	if len(picture) == 0 || len(picture) > maxPicture || bytes.Equal(picture, l.lastPicture) {
		return
	}
	l.newCopy("", picture)
}

func (l *link) newCopy(text string, picture []byte) {
	l.setCopy(text, picture, time.Now())
	l.clipID++
	l.unsent = true
	l.flush()
}

// setCopy: the newest copy replaces everything older, including a picture that is still on its way.
func (l *link) setCopy(text string, picture []byte, at time.Time) {
	l.lastText, l.lastPicture, l.lastAt = text, picture, at
	l.unsent, l.pictureAt, l.fromPhone = false, -1, false
}

func (l *link) known() time.Time {
	if l.codeAt.After(l.lastAt) {
		return l.codeAt
	}
	return l.lastAt
}

// ago is the time of something the phone says is this many milliseconds old.
func ago(age []byte) time.Time {
	const most = uint64(100 * 365 * 24 * time.Hour / time.Millisecond)
	return time.Now().Add(-time.Duration(min(binary.BigEndian.Uint64(age), most)) * time.Millisecond)
}

// newer says when a copy from the phone was made, or false if something newer is known. Bluetooth delays blur the time a
// little, so of two copies from the phone the one with the higher number is newer.
func (l *link) newer(id uint32, age []byte) (time.Time, bool) {
	at, known := ago(age), l.known()
	if !at.Before(known) {
		return at, true
	}
	return known, l.fromPhone && id > l.phoneClip && known.Sub(at) < 5*time.Second
}

// ring starts or stops ringing on the phone.
func (l *link) ring(on bool) {
	if !l.secure {
		return
	}
	var b byte
	if on {
		b = 1
	}
	l.seal([]byte{inRing, b})
}

func (l *link) onMessage(m []byte) {
	if len(m) == 0 {
		return
	}
	if err := l.handle(m[0], m[1:]); err != nil {
		note("the phone's message was refused: %v", err)
		l.endSession()
		l.host.authenticationFailed()
		l.host.stateChanged()
	}
}

func (l *link) handle(kind byte, body []byte) error {
	switch kind {
	case pairPhone:
		if l.pairKey == nil || l.candidate != nil || len(body) != 81 {
			return nil
		}
		theirs, err := ecdh.P256().NewPublicKey(body[:65])
		if err != nil {
			return err
		}
		secret, err := l.pairKey.ECDH(theirs)
		if err != nil {
			return err
		}
		mine := l.pairKey.PublicKey().Bytes()
		l.candidate = derive(secret, join(l.pairNonce, body[65:]), "clipbridge pair v1")
		l.host.send(join([]byte{pairReveal}, mine, l.pairNonce))
		l.host.showCode(sixDigits([]byte("clipbridge code v1"), mine, body[:65], l.pairNonce, body[65:]))
	case pairReject:
		if l.awaitingPhone {
			l.awaitingPhone = false
			l.host.setPairingKey(nil)
			l.endSession()
			l.host.pairingEnded(false)
		} else if l.pairKey != nil {
			shown := l.candidate != nil
			l.endPairing()
			if shown {
				l.host.pairingEnded(false)
			} else {
				l.host.phoneNotReady()
			}
		}
	case kindNotReady:
		l.endSession()
		l.host.phoneNotReady()
	case kindHello:
		key := l.host.pairingKey()
		if l.helloNonce == nil || key == nil || len(body) != 17 || body[0] != version {
			return nil
		}
		salt := join(l.helloNonce, body[1:])
		l.helloNonce = nil
		l.sending, l.opening = sealer(derive(key, salt, "mac to phone")), sealer(derive(key, salt, "phone to mac"))
		l.seal([]byte{inAuth})
	case kindSealed:
		if l.opening == nil || len(body) < 8+16+1 {
			return nil
		}
		if binary.BigEndian.Uint64(body) != l.opened {
			return errors.New("a message is missing or was repeated")
		}
		plain, err := l.opening.Open(nil, nonce(l.opened), body[8:], nil)
		if err != nil {
			return errors.New("the keys do not match")
		}
		l.opened++
		if !l.secure {
			l.secure = true
			if l.awaitingPhone {
				l.awaitingPhone = false
				l.host.pairingEnded(true)
			}
			l.host.stateChanged()
			l.seal(join([]byte{inName}, []byte(shortened(l.host.deviceName(), 180))))
			l.flush()
		}
		l.inner(plain)
	}
	return nil
}

func (l *link) inner(p []byte) {
	if len(p) == 0 {
		return
	}
	switch kind := p[0]; {
	case kind == inClip && len(p) >= 13:
		id := binary.BigEndian.Uint32(p[1:])
		// The most recent copy wins, whichever device it was made on.
		if at, ok := l.newer(id, p[5:13]); ok && len(p) > 13 && utf8.Valid(p[13:]) {
			text := string(p[13:])
			changed := text != l.lastText
			l.setCopy(text, nil, at)
			l.phoneClip, l.fromPhone = id, true
			if changed {
				l.host.applyClip(text)
			}
		}
		l.seal(join([]byte{inAck}, p[1:5]))
	case kind == inAck && len(p) == 5:
		if !l.unsent || binary.BigEndian.Uint32(p[1:]) != l.clipID {
			return
		}
		l.unsent = false
		if l.lastPicture != nil {
			l.host.pictureDelivered(len(l.lastPicture), time.Since(l.pictureFrom))
		}
	case kind == inPicture && len(p) == 17:
		at, ok := l.newer(binary.BigEndian.Uint32(p[1:]), p[5:13])
		size := binary.BigEndian.Uint32(p[13:])
		l.incoming = nil
		if !ok || size == 0 || size > maxPicture {
			l.seal(join([]byte{inAck}, p[1:5]))
			return
		}
		l.incoming = &incomingPicture{id: bytes.Clone(p[1:5]), at: at, size: int(size)}
		l.pictureAt = -1 // ours is older; leave the air to the newer one
	case kind == inPart && len(p) > 5:
		i := l.incoming
		if i == nil || !bytes.Equal(i.id, p[1:5]) {
			return
		}
		i.data = append(i.data, p[5:]...)
		if len(i.data) < i.size {
			return
		}
		l.incoming = nil
		if len(i.data) == i.size && !i.at.Before(l.known()) {
			l.setCopy("", i.data, i.at)
			l.phoneClip, l.fromPhone = binary.BigEndian.Uint32(i.id), true
			l.host.applyPicture(i.data)
		}
		l.seal(join([]byte{inAck}, i.id))
	case kind == inCode && len(p) > 13:
		if at := ago(p[5:13]); !at.Before(l.known()) && utf8.Valid(p[13:]) {
			l.codeAt = at
			// The clipboard changes, so copying the same text again must be sent again.
			if !l.unsent {
				l.lastText, l.lastPicture = "", nil
			}
			l.host.applyCode(string(p[13:]))
		}
		l.seal(join([]byte{inCodeAck}, p[1:5]))
	case kind >= inFile && kind <= inNetworkIs:
		l.host.onFileMessage(kind, p[1:])
	case kind == inName && len(p) > 1:
		l.host.phoneName(cleanName(string(p[1:])))
	case kind == inFindable && len(p) == 2:
		l.host.beFindable(p[1] == 1)
	case kind == inStatus && len(p) == 3:
		l.host.phoneStatus(int(p[1]), p[2]&1 != 0, p[2]&2 != 0)
	}
}

func (l *link) flush() {
	if !l.secure || !l.unsent {
		return
	}
	age := max(0, time.Since(l.lastAt))
	if age > maxAge {
		l.unsent = false
		return
	}
	label := join(be32(l.clipID), be64(uint64(age.Milliseconds())))
	if l.lastPicture == nil {
		l.seal(join([]byte{inClip}, label, []byte(l.lastText)))
		return
	}
	l.pictureAt, l.pictureFrom = 0, time.Now()
	l.seal(join([]byte{inPicture}, label, be32(uint32(len(l.lastPicture)))))
	l.sendMore()
}

// sendFileMessage returns whether the phone is connected and the message was sent.
func (l *link) sendFileMessage(kind byte, body []byte) bool {
	if l.secure {
		l.seal(join([]byte{kind}, body))
	}
	return l.secure
}

// sendMore sends the next part of a picture, if one is on its way. Called whenever Bluetooth has room again.
func (l *link) sendMore() bool {
	if !l.secure || l.pictureAt < 0 || l.lastPicture == nil {
		return false
	}
	from := l.pictureAt
	to := min(from+partBytes, len(l.lastPicture))
	if l.pictureAt = to; to == len(l.lastPicture) {
		l.pictureAt = -1
	}
	l.seal(join([]byte{inPart}, be32(l.clipID), l.lastPicture[from:to]))
	return true
}

func (l *link) seal(plain []byte) {
	if l.sending == nil {
		return
	}
	c := l.sent
	l.sent++
	l.host.send(join([]byte{kindSealed}, be64(c), l.sending.Seal(nil, nonce(c), plain, nil)))
}

func (l *link) endPairing() { l.pairKey, l.candidate = nil, nil }

func (l *link) endSession() {
	l.helloNonce, l.sending, l.opening = nil, nil, nil
	l.sent, l.opened, l.secure = 0, 0, false
	l.pictureAt, l.incoming = -1, nil
}
