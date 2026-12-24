package main

import (
	"bytes"
	"errors"
	"net"
	"os"
	"path/filepath"
	"sync"
	"time"
)

var (
	errUnreachable  = errors.New("unreachable")
	errDeclined     = errors.New("declined")
	errFull         = errors.New("not enough space")
	errBusy         = errors.New("busy")
	errLocked       = errors.New("locked")
	errNotConfirmed = errors.New("the code was not confirmed")
	errCannotOpen   = errors.New("cannot open the file")
	errStopped      = errors.New("stopped")
	errNotSaved     = errors.New("not saved")
)

type visitFile struct {
	path, name string
	size       uint64
	id, key    []byte
}

// phoneVisit sends files to a phone this PC is not paired with, once its user has accepted them (see ../PROTOCOL.md). The
// counterpart of nearbyServer. All calls here and from here are on the main thread unless they say otherwise.
type phoneVisit struct {
	files []visitFile
	// connect runs on another thread.
	connect func() net.Conn
	// kept is the key from an earlier time with this phone, name this PC's.
	kept []byte
	name string

	// onCode: both screens show the code; the user compares them and calls confirm.
	onCode func(string)
	// onStart: the phone's user has accepted, and the files are on their way.
	onStart func()
	// onProgress tells how much of everything has arrived, and whether the connection is lost at the moment.
	onProgress func(moved uint64, lost bool)
	// onEnd comes once, also after cancel.
	onEnd func(error)
	// remember: the phone always accepts this PC from now on, or has forgotten it when the key is nil. On another thread.
	remember func(key []byte)
	// patience is how long the user has to compare the code after the phone's user has accepted, lostPatience how long a lost
	// phone has to come back.
	patience, lostPatience time.Duration

	confirmed chan struct{}
	once      sync.Once
	mu        sync.Mutex
	door      *wire
	over      bool
	session   *nearbySession
	current   *fileServer
	reason    error
}

func newPhoneVisit(paths []string, sizes []uint64, kept []byte, name string, connect func() net.Conn) *phoneVisit {
	v := &phoneVisit{connect: connect, kept: kept, name: name, confirmed: make(chan struct{}), patience: 80 * time.Second, lostPatience: 2 * time.Minute,
		onCode: func(string) {}, onStart: func() {}, onProgress: func(uint64, bool) {}, onEnd: func(error) {}, remember: func([]byte) {}}
	for i, p := range paths {
		v.files = append(v.files, visitFile{path: p, name: safeName(filepath.Base(p)), size: sizes[i], id: random(4), key: random(32)})
	}
	return v
}

func (v *phoneVisit) start() {
	go func() {
		problem := v.run()
		v.mu.Lock()
		if v.reason != nil {
			problem = v.reason
		}
		v.over = true
		c := v.door
		v.mu.Unlock()
		if c != nil {
			c.Close()
		}
		onMain(func() { v.onEnd(problem) })
	}()
}

// confirm: the user says that the phone shows the same code.
func (v *phoneVisit) confirm() { v.once.Do(func() { close(v.confirmed) }) }

func (v *phoneVisit) cancel() {
	go func() {
		v.mu.Lock()
		s, moving := v.session, v.current != nil
		v.mu.Unlock()
		if moving {
			s.write([]byte{saysStopped}) // so that the phone doesn't try again
		}
		v.stop(errStopped)
	}()
}

func (v *phoneVisit) stop(why error) {
	v.mu.Lock()
	if v.over {
		v.mu.Unlock()
		return
	}
	v.over, v.reason = true, why
	c, s := v.door, v.current
	v.mu.Unlock()
	if c != nil {
		c.Close()
	}
	if s != nil {
		s.cancel()
	}
	v.confirm()
}

func (v *phoneVisit) isOver() bool {
	v.mu.Lock()
	defer v.mu.Unlock()
	return v.over
}

func (v *phoneVisit) run() error {
	conn := v.connect()
	if conn == nil {
		return errUnreachable
	}
	c := newWire(conn, 10*time.Second)
	v.mu.Lock()
	v.door = c
	over := v.over
	v.mu.Unlock()
	if over {
		return errStopped
	}
	session, err := visitPhone(c, v.kept)
	if err != nil {
		return err
	}
	if session.code == "" {
		v.confirm()
	} else {
		onMain(func() { v.onCode(session.code) })
	}
	var size uint64
	for _, f := range v.files {
		size += f.size
	}
	if err := session.write(join(be16(len(v.files)), be64(size), []byte(shortened(v.name, 180)))); err != nil {
		return err
	}
	c.limit(75 * time.Second) // the phone's user may need a minute
	said, err := session.read()
	if err != nil {
		return err
	}
	switch said[0] {
	case answerAccept, answerAlways:
	case answerFull:
		return errFull
	case answerBusy:
		return errBusy
	case answerLocked:
		return errLocked
	default:
		return errDeclined
	}
	select {
	case <-v.confirmed:
	case <-time.After(v.patience):
		return errNotConfirmed
	}
	if v.isOver() {
		return errStopped
	}
	// The phone connects here for the files.
	d, err := openDoor()
	if err != nil {
		return errLost
	}
	defer d.close()
	for _, f := range v.files {
		if err := session.write(join(f.id, be64(f.size), f.key, []byte(f.name))); err != nil {
			return err
		}
	}
	if err := session.write(be16(int(d.port))); err != nil {
		return err
	}
	if said[0] == answerAlways {
		v.remember(session.keep)
	} else if session.code != "" {
		v.remember(nil)
	}
	onMain(v.onStart)
	c.limit(0)
	v.mu.Lock()
	v.session = session
	v.mu.Unlock()
	go v.listen(session)
	var before uint64
	for _, f := range v.files {
		if err := v.send(f, before, d); err != nil {
			return err
		}
		before += f.size
	}
	return nil
}

// listen to what the phone says while files move. Silence only means that this connection was lost.
func (v *phoneVisit) listen(session *nearbySession) {
	for {
		m, err := session.read()
		if err != nil {
			return
		}
		switch m[0] {
		case saysStopped:
			v.stop(errStopped)
			return
		case saysFailed:
			v.stop(errNotSaved)
			return
		case saysSaved:
			v.mu.Lock()
			s := v.current
			v.mu.Unlock()
			if s != nil && bytes.Equal(s.id, m[1:]) {
				s.confirmed()
			}
		}
	}
}

func (v *phoneVisit) send(f visitFile, before uint64, d *door) error {
	file, err := os.Open(f.path)
	if err != nil {
		v.session.write([]byte{saysStopped})
		return errCannotOpen
	}
	defer file.Close()
	s := newFileServer(f.id, f.key, f.size, file, nil, d)
	s.patience = v.lostPatience
	var mu sync.Mutex
	var moved uint64
	show := sparingly(50*time.Millisecond, func(n uint64) { onMain(func() { v.onProgress(before+n, false) }) })
	s.onProgress = func(n uint64) {
		mu.Lock()
		moved = n
		mu.Unlock()
		show(n)
	}
	s.onLost = func() {
		mu.Lock()
		n := moved
		mu.Unlock()
		onMain(func() { v.onProgress(before+n, true) })
	}
	closed := make(chan struct{})
	var problem error
	s.onEnd = func(err error) { problem = err }
	s.onClosed = func() { close(closed) }
	v.mu.Lock()
	v.current = s
	over := v.over
	v.mu.Unlock()
	if over {
		return errStopped
	}
	s.listen(func(uint16) {})
	<-closed
	if errors.Is(problem, errBadData) {
		v.session.write([]byte{saysStopped})
		return errCannotOpen
	}
	if problem != nil {
		return errLost
	}
	onMain(func() { v.onProgress(before+f.size, false) })
	return nil
}
