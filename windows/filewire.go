package main

import (
	"crypto/hmac"
	"crypto/sha256"
	"encoding/binary"
	"errors"
	"os"
	"path/filepath"
	"regexp"
	"strings"
	"sync"
	"time"
	"unicode"
)

const (
	// The largest block, and the one to start with: over a slow connection, small ones show better how far it is.
	maxBlock, firstBlock = 128 << 10, 16 << 10
	// In the number of parts: whoever receives says how far it is.
	tellsFlag      = 0x80
	soFar, allDone = 1, 2
)

var (
	errBadData      = errors.New("the data was wrong")
	errLost         = errors.New("the connection was lost")
	errCancelled    = errors.New("cancelled")
	errCannotListen = errors.New("cannot listen")
)

// keepAwake keeps Windows from sleeping in the middle of a file, until what it returns is called.
var keepAwake = func() func() { return func() {} }

// fileServer moves one file over direct connections from the phone (see ../PROTOCOL.md). The PC listens and the phone
// connects, whichever way the file goes. The key came over an encrypted link, so nobody else on the network can take part.
//
// A lost connection does not end the transfer: the phone connects again and both carry on where they were. A large file from
// the phone comes in several parts at once, each over its own connection, because that is faster over Wi-Fi.
type fileServer struct {
	id, key []byte
	size    uint64
	file    *os.File
	// save is nil when the file goes to the phone. Otherwise it closes the file and gives it its name.
	save func() error
	// given is a door that is used for several files in a row; it stays open.
	given *door

	// These are called on other threads, and onEnd exactly once.
	onProgress func(uint64)
	onEnd      func(error)
	// onLost: no connection is left, and the phone has to find this PC again. Repeated while that lasts.
	onLost func()
	// onClosed: nothing listens any more. After the end, because the phone may ask for the last answer again.
	onClosed func()
	// patience is how long the phone has to come back.
	patience time.Duration

	mu                        sync.Mutex
	parts                     []*filePart
	strangers                 int
	hasStarted, ended, broken bool
	alive                     time.Time
}

type filePart struct {
	from, size uint64
	turn       sync.Mutex
	// there is how much of what moved has certainly arrived.
	moved, there   uint64
	conn           *wire
	complete, told bool
}

func newFileServer(id, key []byte, size uint64, file *os.File, save func() error, given *door) *fileServer {
	return &fileServer{id: id, key: key, size: size, file: file, save: save, given: given, patience: 2 * time.Minute, alive: time.Now(),
		onProgress: func(uint64) {}, onEnd: func(error) {}, onLost: func() {}, onClosed: func() {}}
}

// started is true once the phone has connected and proved that it has the key.
func (s *fileServer) started() bool {
	s.mu.Lock()
	defer s.mu.Unlock()
	return s.hasStarted
}

func (s *fileServer) cancel() { s.end(errCancelled) }

// confirmed: the phone said over another way that it has the whole file.
func (s *fileServer) confirmed() {
	s.mu.Lock()
	for _, p := range s.parts {
		p.told = true
	}
	s.mu.Unlock()
	s.end(nil)
}

func (s *fileServer) end(problem error) {
	s.mu.Lock()
	if s.ended {
		s.mu.Unlock()
		return
	}
	s.ended, s.broken, s.alive = true, problem != nil, time.Now()
	if s.broken {
		for _, p := range s.parts {
			if p.conn != nil {
				p.conn.Close()
			}
		}
	}
	s.mu.Unlock()
	s.onEnd(problem)
}

func (s *fileServer) all(is func(*filePart) bool) bool {
	for _, p := range s.parts {
		if !is(p) {
			return false
		}
	}
	return true
}

// answered is true when nothing is left to say.
func (s *fileServer) answered() bool {
	return s.ended && (s.broken || s.all(func(p *filePart) bool { return p.told }))
}

func (s *fileServer) listen(ready func(port uint16)) {
	go func() {
		defer func() { s.onClosed() }()
		d := s.given
		if d == nil {
			var err error
			if d, err = openDoor(); err != nil {
				s.end(errCannotListen)
				return
			}
			defer d.close()
		}
		var sleep func()
		defer func() {
			if sleep != nil {
				sleep()
			}
		}()
		tick := time.NewTicker(100 * time.Millisecond)
		defer tick.Stop()
		lastTold := time.Now()
		ready(d.port)
		for {
			s.mu.Lock()
			quiet := time.Since(s.alive)
			// After the end, a phone that missed the last answer may ask for it again.
			over := s.answered() || s.ended && quiet > 5*time.Second
			away := (s.hasStarted || s.given != nil) && !s.ended && s.all(func(p *filePart) bool { return p.conn == nil })
			started := s.hasStarted
			s.mu.Unlock()
			if over {
				return
			}
			if started && sleep == nil {
				sleep = keepAwake()
			}
			if away {
				if quiet > s.patience {
					s.end(errLost)
					return
				}
				if quiet > time.Second && time.Since(lastTold) > 3*time.Second {
					lastTold = time.Now()
					s.onLost()
				}
			}
			c := d.next
			if d.next = nil; c == nil {
				select {
				case c = <-d.conns:
				case <-tick.C:
					continue
				}
			}
			s.mu.Lock()
			late := s.answered()
			full := s.strangers >= 12
			if !late && !full {
				s.strangers++
			}
			s.mu.Unlock()
			if late {
				if s.given == nil {
					c.Close()
				} else {
					d.next = c // a connection after the end is for the next file
				}
				return
			}
			if full {
				c.Close()
				continue
			}
			go func() {
				defer c.Close()
				s.greet(newWire(c, 5*time.Second))
			}()
		}
	}()
}

func (s *fileServer) derive(what string, more ...[]byte) []byte {
	return derive(s.key, join(s.id, join(more...)), "relay file "+what)
}

func proof(key []byte, parts ...[]byte) []byte {
	h := hmac.New(sha256.New, key)
	h.Write(join(parts...))
	return h.Sum(nil)
}

// greet: anyone on the network can connect, so nothing happens until the first bytes prove it is the phone:
// `nonce 8 | part 1 | parts 1 | offset 8 | proof 32`. The answer is `offset 8 | proof 32`.
func (s *fileServer) greet(c *wire) {
	hello, err := c.take(50)
	s.mu.Lock()
	s.strangers--
	s.mu.Unlock()
	if err != nil || !hmac.Equal(hello[18:], proof(s.derive("hello"), hello[:18])) {
		return
	}
	nonce, index, count := hello[:8], int(hello[8]), int(hello[9]&^tellsFlag)
	tells, offset := hello[9]&tellsFlag != 0, binary.BigEndian.Uint64(hello[10:])
	s.mu.Lock()
	if len(s.parts) == 0 && count >= 1 && count <= 8 {
		s.parts = splitFile(s.size, count)
	}
	if s.broken || len(s.parts) != count || index >= count {
		s.mu.Unlock()
		return
	}
	part := s.parts[index]
	if part.conn != nil {
		part.conn.Close() // the phone gave up on it, even if this PC has not noticed
	}
	s.mu.Unlock()
	part.turn.Lock()
	defer part.turn.Unlock()
	s.mu.Lock()
	if s.broken {
		s.mu.Unlock()
		return
	}
	part.conn, s.hasStarted, s.alive = c, true, time.Now()
	s.mu.Unlock()
	defer func() {
		s.mu.Lock()
		part.conn = nil
		s.mu.Unlock()
	}()
	c.limit(10 * time.Second) // when nothing moves for that long, the phone connects again
	err = s.move(c, part, join(nonce, []byte{byte(index)}), nonce, offset, tells)
	if errors.Is(err, errLost) {
		s.mu.Lock()
		s.alive = time.Now()
		s.mu.Unlock()
	} else if err != nil {
		s.end(err)
	}
}

func (s *fileServer) move(c *wire, part *filePart, own, nonce []byte, offset uint64, tells bool) error {
	if s.save == nil {
		if len(s.parts) != 1 || offset > s.size {
			return errBadData
		}
		s.mu.Lock()
		part.moved, part.there = offset, offset
		s.mu.Unlock()
	}
	at := be64(part.moved)
	if err := c.put(join(at, proof(s.derive("reply"), nonce, at))); err != nil {
		return err
	}
	if s.save == nil {
		return s.send(part, c, own, tells)
	}
	return s.receive(part, c, own, tells)
}

// splitFile says where each part starts and how long it is. All but the last are whole blocks.
func splitFile(size uint64, count int) []*filePart {
	each := (size/uint64(count) + maxBlock - 1) / maxBlock * maxBlock
	var parts []*filePart
	for n := range uint64(count) {
		from := min(size, n*each)
		to := min(size, from+each)
		if n == uint64(count)-1 {
			to = size
		}
		parts = append(parts, &filePart{from: from, size: to - from})
	}
	return parts
}

// progress notes how much of a part has moved, and how much of it the other side certainly has.
func (s *fileServer) progress(part *filePart, moved, there uint64) {
	s.mu.Lock()
	part.moved = max(part.moved, moved)
	part.there = min(part.moved, max(part.there, there))
	s.alive = time.Now()
	var all uint64
	for _, p := range s.parts {
		all += p.there
	}
	s.mu.Unlock()
	s.onProgress(all)
}

func (s *fileServer) send(part *filePart, c *wire, own []byte, tells bool) error {
	seal, sent := sealer(s.derive("data", own)), part.moved
	answers, heard := make(chan error, 1), false
	c.limitReading(0) // silence means nothing while blocks are on their way
	go func() { answers <- s.hear(part, c, own, tells) }()
	defer func() {
		c.Close()
		if !heard {
			<-answers
		}
	}()
	plain, box := make([]byte, 1+maxBlock), make([]byte, 0, 4+1+maxBlock+16)
	for counter, block := uint64(0), firstBlock; ; counter++ {
		want := int(min(uint64(block), s.size-sent))
		if n, _ := s.file.ReadAt(plain[1:1+want], int64(sent)); n != want {
			return errBadData // the file has become shorter
		}
		sent += uint64(want)
		if plain[0] = 0; sent == s.size {
			plain[0] = 1
		}
		box = binary.BigEndian.AppendUint32(box[:0], uint32(1+want+16))
		box = seal.Seal(box, nonce(counter), plain[:1+want], nil)
		since := time.Now()
		if tells {
			s.progress(part, sent, 0) // before, because the answer may come at once
		}
		if err := c.put(box); err != nil {
			return err
		}
		if took := time.Since(since); took < 30*time.Millisecond {
			block = min(maxBlock, block*2)
		} else if took > 250*time.Millisecond {
			block = max(firstBlock, block/2)
		}
		if !tells {
			s.progress(part, sent, sent)
		}
		if sent == s.size {
			break
		}
		select {
		case err := <-answers:
			heard = true
			if err == nil {
				err = errBadData // done, before it had everything
			}
			return err
		default:
		}
	}
	c.limitReading(30 * time.Second) // the phone is saving
	err := <-answers
	if heard = true; err != nil {
		return err
	}
	s.mu.Lock()
	part.told = true
	s.mu.Unlock()
	s.end(nil)
	return nil
}

// hear listens to what the phone says about a file it receives, until it is done.
func (s *fileServer) hear(part *filePart, c *wire, own []byte, tells bool) error {
	for tells {
		what, err := c.take(1)
		if err != nil {
			return err
		}
		if what[0] == allDone {
			break
		}
		if what[0] != soFar {
			return errBadData
		}
		has, err := c.take(8)
		if err != nil {
			return err
		}
		s.progress(part, 0, binary.BigEndian.Uint64(has))
	}
	done, err := c.take(32)
	if err != nil {
		return err
	}
	if !hmac.Equal(done, s.derive("done", own)) {
		return errBadData
	}
	return nil
}

func (s *fileServer) receive(part *filePart, c *wire, own []byte, tells bool) error {
	open, got := sealer(s.derive("data", own)), part.moved
	var length [4]byte
	var told time.Time
	buffer := make([]byte, maxBlock+17)
	for counter, last := uint64(0), false; !last; counter++ {
		if err := c.fill(length[:]); err != nil {
			return err
		}
		n := binary.BigEndian.Uint32(length[:])
		if n < 17 || n > maxBlock+17 {
			return errBadData
		}
		if err := c.fill(buffer[:n]); err != nil {
			return err
		}
		plain, err := open.Open(buffer[:0], nonce(counter), buffer[:n], nil)
		if err != nil {
			return errBadData
		}
		last = plain[0] == 1
		end := got + uint64(len(plain)-1)
		if end > part.size || last && end != part.size {
			return errBadData
		}
		if len(plain) > 1 {
			if _, err := s.file.WriteAt(plain[1:], int64(part.from+got)); err != nil {
				return err
			}
		}
		got = end
		s.progress(part, got, got)
		if tells && !last && time.Since(told) > 50*time.Millisecond {
			told = time.Now()
			if err := c.put(join([]byte{soFar}, be64(got))); err != nil {
				return err
			}
		}
	}
	// Whoever completes the last part saves the file, before telling the phone.
	s.mu.Lock()
	whole := !part.complete
	part.complete = true
	whole = whole && s.all(func(p *filePart) bool { return p.complete })
	s.mu.Unlock()
	if whole {
		if err := s.save(); err != nil {
			return err
		}
		s.end(nil)
	}
	done := s.derive("done", own)
	if tells {
		done = join([]byte{allDone}, done)
	}
	if err := c.put(done); err != nil {
		return err
	}
	s.mu.Lock()
	part.told = true
	s.mu.Unlock()
	return nil
}

// Names that mean a device in Windows, whatever their ending.
var reserved = regexp.MustCompile(`(?i)^(con|prn|aux|nul|com[0-9¹²³]|lpt[0-9¹²³])\s*(\.|$)`)

// safeName is a file name that can't point anywhere else or hide itself, and that Windows accepts.
func safeName(s string) string {
	s = strings.Map(func(r rune) rune {
		if unicode.IsControl(r) || turnsText(r) || r == unicode.ReplacementChar || strings.ContainsRune(`/:\<>"|?*`, r) {
			return '_'
		}
		return r
	}, s)
	s = strings.TrimLeftFunc(s, func(r rune) bool { return r == '.' || unicode.IsSpace(r) })
	trim := func(s string) string {
		return strings.TrimRightFunc(s, func(r rune) bool { return r == '.' || unicode.IsSpace(r) })
	}
	s = trim(s)
	if reserved.MatchString(s) {
		s = "_" + s
	}
	if r := []rune(s); len(r) > 120 {
		end := []rune(filepath.Ext(s))
		if len(end) > 12 {
			end = nil
		}
		s = trim(string(r[:120-len(end)]) + string(end))
	}
	if s == "" {
		return "File"
	}
	return s
}
