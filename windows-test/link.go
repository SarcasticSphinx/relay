package main

import (
	"bytes"
	"crypto/aes"
	"crypto/cipher"
	"crypto/ecdh"
	"crypto/hkdf"
	"crypto/rand"
	"crypto/sha256"
	"encoding/binary"
	"errors"
	"fmt"
	"time"
)

// The computer's half of Relay's protocol (see ../PROTOCOL.md): pairing, the encrypted connection, texts, and pictures for the speed test.

const (
	pairCommit, pairPhone, pairReveal, pairReject = 1, 2, 3, 5
	kindHello, kindNotReady, kindSealed           = 0x10, 0x11, 0x20
	inAuth, inClip, inAck, inCode, inCodeAck      = 1, 2, 3, 4, 5
	inName, inPicture, inPart                     = 9, 10, 11
	version                                       = 1
	maxMessage                                    = 1 << 20
	maxPicture                                    = 4 << 20
)

// host is what the protocol needs from the program around it.
type host interface {
	send(message []byte)
	// showCode asks the user to compare the code. The answer goes to confirm.
	showCode(code string)
	pairingEnded(ok bool)
	// notReady means that the phone does not want to pair or talk right now. Try again a little later.
	notReady()
	secured()
	phoneName(name string)
	text(s string)
	delivered(took time.Duration)
	picture(size int, took time.Duration)
	broken(err error)
}

type link struct {
	host host
	name string
	key  []byte // from pairing

	pairKey              *ecdh.PrivateKey
	pairNonce, candidate []byte
	// This side said that the codes are the same, but the phone may not have yet.
	awaitingPhone bool

	helloNonce       []byte
	sending, opening cipher.AEAD
	sent, opened     uint64
	secure           bool

	clipID          uint32
	clipSent        time.Time
	pictureID       uint32
	pictureSize     int
	pictureGot      int
	pictureStarted  time.Time
	pictureExpected bool
}

func random(n int) []byte {
	b := make([]byte, n)
	rand.Read(b)
	return b
}

func join(parts ...[]byte) []byte { return bytes.Join(parts, nil) }

func derive(secret, salt []byte, info string) []byte {
	k, err := hkdf.Key(sha256.New, secret, salt, info, 32)
	if err != nil {
		panic(err)
	}
	return k
}

func sealer(key []byte) cipher.AEAD {
	b, err := aes.NewCipher(key)
	if err != nil {
		panic(err)
	}
	g, err := cipher.NewGCM(b)
	if err != nil {
		panic(err)
	}
	return g
}

func nonce(counter uint64) []byte { return binary.BigEndian.AppendUint64(make([]byte, 4), counter) }

// begin starts on a fresh connection: with pairing the first time, and with the kept key after that.
func (l *link) begin() {
	if l.key != nil {
		l.hello()
		return
	}
	k, err := ecdh.P256().GenerateKey(rand.Reader)
	if err != nil {
		l.host.broken(err)
		return
	}
	l.pairKey, l.pairNonce, l.candidate = k, random(16), nil
	h := sha256.Sum256(join(k.PublicKey().Bytes(), l.pairNonce))
	l.host.send(join([]byte{pairCommit}, h[:]))
}

func (l *link) hello() {
	l.endSession()
	l.helloNonce = random(16)
	l.host.send(join([]byte{kindHello, version}, l.helloNonce))
}

func (l *link) confirm(same bool) {
	if l.candidate == nil {
		return
	}
	k := l.candidate
	l.pairKey, l.candidate = nil, nil
	if !same {
		l.host.send([]byte{pairReject})
		l.host.pairingEnded(false)
		return
	}
	l.key, l.awaitingPhone = k, true
	l.hello()
}

func (l *link) disconnected() {
	l.endSession()
	l.pairKey, l.candidate = nil, nil
	if l.awaitingPhone { // the phone may never have said yes
		l.key, l.awaitingPhone = nil, false
	}
}

func (l *link) endSession() {
	l.helloNonce, l.sending, l.opening = nil, nil, nil
	l.sent, l.opened, l.secure, l.pictureExpected = 0, 0, false, false
}

func (l *link) seal(plain []byte) {
	if l.sending == nil {
		return
	}
	c := l.sent
	l.sent++
	l.host.send(join([]byte{kindSealed}, binary.BigEndian.AppendUint64(nil, c), l.sending.Seal(nil, nonce(c), plain, nil)))
}

func (l *link) copied(text string) bool {
	if !l.secure || text == "" || len(text) > 512<<10 {
		return false
	}
	l.clipID++
	l.clipSent = time.Now()
	head := binary.BigEndian.AppendUint32([]byte{inClip}, l.clipID)
	l.seal(join(binary.BigEndian.AppendUint64(head, 0), []byte(text)))
	return true
}

func (l *link) message(m []byte) {
	if len(m) == 0 {
		return
	}
	if err := l.handle(m[0], m[1:]); err != nil {
		l.endSession()
		l.host.broken(err)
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
		h := sha256.Sum256(join([]byte("clipbridge code v1"), mine, body[:65], l.pairNonce, body[65:]))
		l.host.showCode(fmt.Sprintf("%06d", binary.BigEndian.Uint32(h[:])%1_000_000))
	case pairReject:
		shown := l.candidate != nil || l.awaitingPhone
		if l.awaitingPhone {
			l.key, l.awaitingPhone = nil, false
			l.endSession()
		}
		l.pairKey, l.candidate = nil, nil
		if shown {
			l.host.pairingEnded(false)
		} else {
			l.host.notReady()
		}
	case kindNotReady:
		l.endSession()
		l.host.notReady()
	case kindHello:
		if l.helloNonce == nil || l.key == nil || len(body) != 17 || body[0] != version {
			return nil
		}
		salt := join(l.helloNonce, body[1:])
		l.helloNonce = nil
		l.sending, l.opening = sealer(derive(l.key, salt, "mac to phone")), sealer(derive(l.key, salt, "phone to mac"))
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
			l.seal(join([]byte{inName}, []byte(l.name)))
			l.host.secured()
		}
		l.inner(plain)
	}
	return nil
}

func (l *link) inner(p []byte) {
	switch {
	case p[0] == inClip && len(p) >= 13:
		l.host.text(string(p[13:]))
		l.seal(join([]byte{inAck}, p[1:5]))
	case p[0] == inAck && len(p) == 5:
		if binary.BigEndian.Uint32(p[1:]) == l.clipID {
			l.host.delivered(time.Since(l.clipSent))
		}
	case p[0] == inCode && len(p) > 13:
		l.seal(join([]byte{inCodeAck}, p[1:5]))
	case p[0] == inName && len(p) > 1:
		l.host.phoneName(string(p[1:]))
	case p[0] == inPicture && len(p) == 17:
		l.pictureID, l.pictureSize = binary.BigEndian.Uint32(p[1:]), int(binary.BigEndian.Uint32(p[13:]))
		l.pictureGot, l.pictureStarted = 0, time.Now()
		l.pictureExpected = l.pictureSize > 0 && l.pictureSize <= maxPicture
		if !l.pictureExpected {
			l.seal(join([]byte{inAck}, p[1:5]))
		}
	case p[0] == inPart && len(p) > 5:
		if !l.pictureExpected || binary.BigEndian.Uint32(p[1:]) != l.pictureID {
			return
		}
		l.pictureGot += len(p) - 5
		if l.pictureGot < l.pictureSize {
			return
		}
		l.pictureExpected = false
		l.seal(join([]byte{inAck}, p[1:5]))
		l.host.picture(l.pictureGot, time.Since(l.pictureStarted))
	}
}

// Packets: one byte (1 = first, 2 = last), then data.

func split(message []byte, size int) [][]byte {
	room := max(1, size-1)
	var out [][]byte
	for at := 0; ; {
		n := min(room, len(message)-at)
		var flags byte
		if at == 0 {
			flags = 1
		}
		if at+n >= len(message) {
			flags |= 2
		}
		out = append(out, join([]byte{flags}, message[at:at+n]))
		if at += n; at >= len(message) {
			return out
		}
	}
}

type joiner struct {
	buffer []byte
	open   bool
}

// add returns a whole message once its last packet is there, otherwise nil.
func (j *joiner) add(p []byte) []byte {
	if len(p) == 0 {
		return nil
	}
	if p[0]&1 != 0 {
		j.buffer, j.open = nil, true
	}
	if !j.open {
		return nil
	}
	if len(j.buffer)+len(p)-1 > maxMessage {
		*j = joiner{}
		return nil
	}
	j.buffer = append(j.buffer, p[1:]...)
	if p[0]&2 == 0 {
		return nil
	}
	whole := j.buffer
	*j = joiner{}
	return whole
}
