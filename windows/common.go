package main

import (
	"bytes"
	"crypto/aes"
	"crypto/cipher"
	"crypto/hkdf"
	"crypto/rand"
	"crypto/sha256"
	"encoding/binary"
	"encoding/hex"
	"fmt"
	"strings"
	"time"
	"unicode"
)

// onMain runs f on the thread that owns the app's state, after everything that is already waiting there. Set once at the start.
var onMain func(f func())

func after(d time.Duration, f func()) *time.Timer { return time.AfterFunc(d, func() { onMain(f) }) }

// note writes to the log. Lengths and states only, never what was copied, and no names of files.
var note = func(format string, v ...any) {}

func random(n int) []byte {
	b := make([]byte, n)
	rand.Read(b)
	return b
}

func join(parts ...[]byte) []byte { return bytes.Join(parts, nil) }

func be16(n int) []byte    { return binary.BigEndian.AppendUint16(nil, uint16(n)) }
func be32(n uint32) []byte { return binary.BigEndian.AppendUint32(nil, n) }
func be64(n uint64) []byte { return binary.BigEndian.AppendUint64(nil, n) }

func hash(parts ...[]byte) []byte {
	h := sha256.Sum256(join(parts...))
	return h[:]
}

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

// sixDigits is the code that must be the same on both screens.
func sixDigits(parts ...[]byte) string {
	return fmt.Sprintf("%06d", binary.BigEndian.Uint32(hash(parts...))%1_000_000)
}

// tag tells a paired phone and PC apart from others, and nobody else can link the two.
func tag(what string, key []byte) string { return hex.EncodeToString(hash([]byte(what), key)[:8]) }

// turnsText is true for the characters that change the direction of text, with which a name can pretend to be another.
func turnsText(r rune) bool { return r >= 0x202A && r <= 0x202E || r >= 0x2066 && r <= 0x2069 }

// shortened cuts text to a number of bytes, but never inside a character.
func shortened(s string, most int) string {
	for len(s) > most {
		r := []rune(s)
		s = string(r[:len(r)-1])
	}
	return s
}

// cleanName is for the names of devices. Anyone nearby can choose one.
func cleanName(s string) string {
	s = strings.TrimSpace(strings.Map(func(r rune) rune {
		if unicode.IsControl(r) || turnsText(r) || r == unicode.ReplacementChar {
			return ' '
		}
		return r
	}, s))
	if s == "" {
		return "Phone"
	}
	if r := []rune(s); len(r) > 60 {
		return string(r[:60])
	}
	return s
}

func capitalized(s string) string {
	r := []rune(s)
	if len(r) == 0 {
		return s
	}
	return string(unicode.ToUpper(r[0])) + string(r[1:])
}

// bytesText is a size as Windows shows it, in units of 1024.
func bytesText(n uint64) string {
	if n < 1024 {
		if n == 1 {
			return "1 byte"
		}
		return fmt.Sprintf("%d bytes", n)
	}
	v, unit := float64(n), 0
	for v >= 1000 && unit < 4 {
		v /= 1024
		unit++
	}
	name := []string{"", "KB", "MB", "GB", "TB"}[unit]
	switch {
	case v < 10:
		return fmt.Sprintf("%.2f %s", v, name)
	case v < 100:
		return fmt.Sprintf("%.1f %s", v, name)
	}
	return fmt.Sprintf("%.0f %s", v, name)
}
