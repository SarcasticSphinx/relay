package main

import (
	"bytes"
	"crypto/cipher"
	"crypto/ecdh"
	"crypto/rand"
	"encoding/binary"
	"net"
	"os"
	"strings"
	"sync"
	"time"
)

// While files move between devices that are not paired: the user stopped them, a file is safe, or it could not be saved.
const saysStopped, saysSaved, saysFailed = 0, 1, 2

// What the receiver's user answers.
const answerAccept, answerAlways, answerDecline, answerFull, answerBusy, answerLocked = 1, 2, 3, 4, 5, 6

// nearbySession is an encrypted connection between this PC and a phone it is not paired with (see ../PROTOCOL.md). Whoever
// sends files makes it.
type nearbySession struct {
	c *wire
	// code is empty when both sides kept a key; otherwise the 6 digits that must be the same on both screens.
	code string
	// keep is what to keep if the receiver always accepts the sender.
	keep          []byte
	seal, open    cipher.AEAD
	mu            sync.Mutex
	sent, arrived uint64
}

// first belongs to the side that made the connection; kept is nil unless both have it.
func newSession(c *wire, secret, kept, first, second, nonces []byte, label string) *nearbySession {
	key := derive(join(secret, kept), nonces, label+" v1")
	s := &nearbySession{c: c, keep: derive(key, nonces, "relay nearby keep"),
		seal: sealer(derive(key, nonces, "mac to phone")), open: sealer(derive(key, nonces, "phone to mac"))}
	if kept == nil {
		s.code = sixDigits([]byte(label+" code v1"), first, second, nonces)
	}
	return s
}

// keyID names a kept key without giving it away.
func keyID(kept []byte) []byte { return hash([]byte("relay nearby id"), kept)[:8] }

// welcome is for a phone that has connected. keys returns the key kept under an id.
func welcome(c *wire, keys func(id []byte) []byte) (*nearbySession, error) {
	// The phone commits to its key first, so nobody in between can search for a matching code.
	first, err := readFrame(c)
	if err != nil {
		return nil, err
	}
	if len(first) != 44 || string(first[:4]) != "RLY1" {
		return nil, errBadData
	}
	kept := keys(first[4:12])
	mine, err := ecdh.P256().GenerateKey(rand.Reader)
	if err != nil {
		return nil, err
	}
	pub, nonce, known := mine.PublicKey().Bytes(), random(16), byte(0)
	if kept != nil {
		known = 1
	}
	if err := writeFrame(c, join([]byte{known}, pub, nonce)); err != nil {
		return nil, err
	}
	reveal, err := readFrame(c)
	if err != nil {
		return nil, err
	}
	if len(reveal) != 81 || !bytes.Equal(hash(reveal), first[12:]) {
		return nil, errBadData
	}
	secret, err := agree(mine, reveal[:65])
	if err != nil {
		return nil, err
	}
	return newSession(c, secret, kept, reveal[:65], pub, join(reveal[65:], nonce), "relay nearby"), nil
}

// visitPhone is for a phone this PC has connected to. kept is the key from an earlier time with it.
func visitPhone(c *wire, kept []byte) (*nearbySession, error) {
	mine, err := ecdh.P256().GenerateKey(rand.Reader)
	if err != nil {
		return nil, err
	}
	pub, nonce, id := mine.PublicKey().Bytes(), random(16), make([]byte, 8)
	if kept != nil {
		id = keyID(kept)
	}
	reveal := join(pub, nonce)
	if err := writeFrame(c, join([]byte("RLP1"), id, hash(reveal))); err != nil {
		return nil, err
	}
	answer, err := readFrame(c)
	if err != nil {
		return nil, err
	}
	if len(answer) != 82 {
		return nil, errBadData
	}
	if err := writeFrame(c, reveal); err != nil {
		return nil, err
	}
	secret, err := agree(mine, answer[1:66])
	if err != nil {
		return nil, err
	}
	if answer[0] != 1 {
		kept = nil
	}
	return newSession(c, secret, kept, pub, answer[1:66], join(nonce, answer[66:]), "relay nearby to phone"), nil
}

func agree(mine *ecdh.PrivateKey, theirs []byte) ([]byte, error) {
	k, err := ecdh.P256().NewPublicKey(theirs)
	if err != nil {
		return nil, err
	}
	return mine.ECDH(k)
}

func readFrame(c *wire) ([]byte, error) {
	b, err := c.take(2)
	if err != nil {
		return nil, err
	}
	n := int(binary.BigEndian.Uint16(b))
	if n == 0 || n > 2048 {
		return nil, errBadData
	}
	return c.take(n)
}

func writeFrame(c *wire, b []byte) error { return c.put(join(be16(len(b)), b)) }

// read is for one thread at a time.
func (s *nearbySession) read() ([]byte, error) {
	b, err := readFrame(s.c)
	if err != nil {
		return nil, err
	}
	plain, err := s.open.Open(nil, nonce(s.arrived), b, nil)
	if err != nil || len(plain) == 0 {
		return nil, errBadData
	}
	s.arrived++
	return plain, nil
}

func (s *nearbySession) write(b []byte) error {
	s.mu.Lock()
	defer s.mu.Unlock()
	c := s.sent
	s.sent++
	return writeFrame(s.c, s.seal.Seal(nil, nonce(c), b, nil))
}

// request is a phone that wants to send something. Its functions are called on the main thread, both ways.
type request struct {
	phone, code string
	count       int
	size        uint64
	// answer is the user's; only the first counts.
	answer     func(byte)
	onProgress func(name string, moved uint64)
	// cancel stops files that are on their way.
	cancel func()
	// onEnd gets the saved files, and whether that was all of them.
	onEnd func(files []string, complete bool)
}

// nearbyServer takes files from phones this PC is not paired with, over the shared network. A new phone is only listened to
// once the user has accepted it; one that is always accepted proves itself with a key both kept.
type nearbyServer struct {
	// onRequest asks the user about a phone that is not always accepted; onArriving: one that is starts sending. On the main thread.
	onRequest, onArriving func(*request)
	// These run on other threads.
	knownKey func(id []byte) []byte
	remember func(id, key []byte, phone string)
	hasRoom  func(uint64) bool
	// create starts a file, and keep gives it its name once it is complete.
	create func(id []byte) (*os.File, error)
	keep   func(temporary, name string) (string, error)

	// patience is how long the user has to answer, and lostPatience how long a phone whose connection was lost has to come back.
	patience, lostPatience time.Duration

	mu       sync.Mutex
	door     *door
	guests   int
	asking   bool
	declined map[string]time.Time
}

func newNearbyServer() *nearbyServer {
	return &nearbyServer{onRequest: func(*request) {}, onArriving: func(*request) {}, knownKey: func([]byte) []byte { return nil },
		remember: func(_, _ []byte, _ string) {}, hasRoom: func(uint64) bool { return true },
		patience: time.Minute, lostPatience: time.Minute, declined: map[string]time.Time{}}
}

// start listens and returns the port; an earlier start ends. Phones that are here already stay.
func (n *nearbyServer) start() (uint16, error) {
	n.stop()
	d, err := openDoor()
	if err != nil {
		return 0, err
	}
	n.mu.Lock()
	n.door = d
	n.mu.Unlock()
	go func() {
		for {
			var c net.Conn
			select {
			case c = <-d.conns:
			case <-d.closed:
				return
			}
			n.mu.Lock()
			full := n.guests >= 4
			if !full {
				n.guests++
			}
			n.mu.Unlock()
			if full {
				c.Close()
				continue
			}
			go func() {
				n.serve(newWire(c, 10*time.Second))
				c.Close()
				n.mu.Lock()
				n.guests--
				n.mu.Unlock()
			}()
		}
	}()
	return d.port, nil
}

func (n *nearbyServer) stop() {
	n.mu.Lock()
	d := n.door
	n.door = nil
	n.mu.Unlock()
	if d != nil {
		d.close()
	}
}

type spoken struct {
	message []byte
	err     error
}

func (n *nearbyServer) serve(c *wire) {
	known := false
	session, err := welcome(c, func(id []byte) []byte {
		key := n.knownKey(id)
		known = key != nil
		return key
	})
	if err != nil {
		return
	}
	// Reading this also proves that a known phone has the kept key.
	offer, err := session.read()
	if err != nil || len(offer) <= 10 {
		return
	}
	r := &request{phone: cleanName(string(offer[10:])), code: session.code, count: int(binary.BigEndian.Uint16(offer)),
		size: binary.BigEndian.Uint64(offer[2:]), onProgress: func(string, uint64) {}, onEnd: func([]string, bool) {}, answer: func(byte) {}}
	r.cancel = func() { c.Close() }
	if r.count < 1 || r.count > 1000 {
		return
	}
	if !n.hasRoom(r.size) {
		session.write([]byte{answerFull})
		return
	}
	// The phone says nothing until it is accepted, but it may hang up.
	c.limitReading(0)
	next := make(chan spoken, 1)
	go func() {
		m, err := session.read()
		next <- spoken{m, err}
	}()
	answer := byte(answerAccept)
	if !known {
		answer = n.ask(r, c, next)
	}
	if answer != answerAccept && answer != answerAlways {
		session.write([]byte{answer})
		return
	}
	if known {
		onMain(func() { n.onArriving(r) })
	}
	files, complete := n.take(c, r, answer, known, session, next)
	onMain(func() { r.onEnd(files, complete) })
}

// take: after the user's yes, the names of the files come, then the files.
func (n *nearbyServer) take(c *wire, r *request, answer byte, known bool, session *nearbySession, next chan spoken) ([]string, bool) {
	// A new phone's user compares the code before the names of the files come.
	if c.limitReading(90 * time.Second); known {
		c.limitReading(30 * time.Second)
	}
	if session.write([]byte{answer}) != nil {
		return nil, false
	}
	var headers [][]byte
	for range r.count {
		var s spoken
		if len(headers) == 0 {
			s = <-next
		} else {
			s.message, s.err = session.read()
		}
		if s.err != nil {
			return nil, false
		}
		headers = append(headers, s.message)
		c.limitReading(10 * time.Second)
	}
	if answer == answerAlways {
		n.remember(keyID(session.keep), session.keep, r.phone)
	}
	d, err := openDoor()
	if err != nil {
		return nil, false
	}
	defer d.close()
	if session.write(be16(int(d.port))) != nil {
		return nil, false
	}
	return n.receive(c, r, headers, d, session)
}

// ask shows the request to the user and waits. One at a time, and not again right after a no.
func (n *nearbyServer) ask(r *request, c *wire, next chan spoken) byte {
	address, _, _ := net.SplitHostPort(c.RemoteAddr().String())
	n.mu.Lock()
	busy := n.asking || time.Since(n.declined[address]) < 30*time.Second
	n.asking = n.asking || !busy
	n.mu.Unlock()
	if busy {
		return answerBusy
	}
	defer func() {
		n.mu.Lock()
		n.asking = false
		n.mu.Unlock()
	}()
	answered := make(chan byte, 1)
	onMain(func() {
		given := false
		r.answer = func(a byte) {
			if !given {
				given = true
				answered <- a
			}
		}
		n.onRequest(r)
	})
	select {
	case a := <-answered:
		if a == answerDecline {
			n.mu.Lock()
			for from, at := range n.declined {
				if time.Since(at) > time.Minute {
					delete(n.declined, from)
				}
			}
			n.declined[address] = time.Now()
			n.mu.Unlock()
		}
		return a
	case <-next: // the phone's user gave up
	case <-time.After(n.patience):
	}
	onMain(func() {
		r.answer(answerDecline)
		r.onEnd(nil, false)
	})
	return answerDecline
}

// receive: the files come one after the other, each over connections of its own that may be lost and made again.
func (n *nearbyServer) receive(c *wire, r *request, headers [][]byte, d *door, session *nearbySession) (files []string, complete bool) {
	var mu sync.Mutex
	var current *fileServer
	stopped := false
	stop := func() {
		mu.Lock()
		stopped = true
		s := current
		mu.Unlock()
		if s != nil {
			s.cancel()
		}
	}
	onMain(func() {
		r.cancel = func() {
			go func() {
				mu.Lock()
				told := stopped
				mu.Unlock()
				if !told {
					session.write([]byte{saysStopped}) // so that the phone doesn't try again
				}
				stop()
			}()
		}
	})
	// The phone says so when its user cancels. Silence only means that the connection was lost.
	c.limitReading(0)
	go func() {
		if m, err := session.read(); err == nil && len(m) == 1 && m[0] == saysStopped {
			stop()
		}
	}()
	var before uint64
	for _, h := range headers {
		if len(h) <= 44 {
			return files, false
		}
		id, size, key, name := h[:4], binary.BigEndian.Uint64(h[4:]), h[12:44], safeName(string(h[44:]))
		if size > r.size-before { // no more than the user agreed to
			return files, false
		}
		file, err := n.create(id)
		if err != nil {
			note("cannot save in Downloads: %v", err)
			return files, false
		}
		saved, sofar := "", before
		s := newFileServer(id, key, size, file, func() (err error) {
			if err = file.Close(); err == nil {
				saved, err = n.keep(file.Name(), name)
			}
			return err
		}, d)
		s.patience = n.lostPatience
		s.onProgress = sparingly(100*time.Millisecond, func(moved uint64) { onMain(func() { r.onProgress(name, sofar+moved) }) })
		good := false
		s.onEnd = func(problem error) { good = problem == nil }
		// Until then the phone may still ask for the last answer, and the next file needs the same port.
		closed := make(chan struct{})
		s.onClosed = func() { close(closed) }
		mu.Lock()
		current = s
		gone := stopped
		mu.Unlock()
		if !gone {
			s.listen(func(uint16) {})
			<-closed
		}
		if !good {
			file.Close()
			os.Remove(file.Name())
			return files, false
		}
		files = append(files, saved)
		before += size
	}
	return files, true
}

// sparingly passes on no more than one number in this time.
func sparingly(every time.Duration, f func(uint64)) func(uint64) {
	var mu sync.Mutex
	var last time.Time
	return func(n uint64) {
		mu.Lock()
		now := time.Since(last) >= every
		if now {
			last = time.Now()
		}
		mu.Unlock()
		if now {
			f(n)
		}
	}
}

// serviceName is a name as a network allows it for a service.
func serviceName(s string) string {
	return shortened(strings.NewReplacer(".", " ", "\\", " ").Replace(s), 63)
}
