package main

import (
	"bytes"
	"encoding/binary"
	"encoding/hex"
	"fmt"
	"os"
	"path/filepath"
	"regexp"
	"strings"
	"time"
)

// What became of a file.
const fileReceived, fileFailed, fileNoNetwork, fileLocked, fileFull, fileCancelled, fileWaiting = 1, 2, 3, 4, 5, 6, 7

const (
	// Left free on the disk after a file has arrived.
	spareRoom = 200 << 20
)

// directNet is the phone's own Wi-Fi network, for when it shares no other with this PC.
type directNet interface {
	// join tells whether this PC is in it, on the main thread.
	join(name, password string, done func(bool))
	joined() bool
	// leave goes back to the usual network.
	leave()
}

// fileSharing sends files to the paired phone and saves the phone's in Downloads, without asking. Files go straight over the
// network. Without a shared one, the phone makes one that this PC joins. Never over Bluetooth, which is far too
// slow for them. Used on the main thread.
type fileSharing struct {
	// send a message to the phone; false when it is not connected.
	send      func(kind byte, body []byte) bool
	phoneName func() string
	// onChange: what the menu says about files that arrive is different now.
	onChange func()
	// onSaved: a file from the phone is in Downloads.
	onSaved func(*incoming)
	// onFailed: a file from the phone won't come. The result says why.
	onFailed  func(i *incoming, result byte)
	addresses func() []string
	direct    directNet

	queue    []queued
	outgoing *outgoing
	incoming *incoming
	// asked waits for the phone to say that it has made a network.
	asked *question
	idle  int
	// hint is why the phone can't make one, if its user can change that.
	hint string
}

type queued struct {
	path     string
	size     uint64
	delivery *delivery
}

type question struct {
	id   []byte
	then func(bool)
}

type outgoing struct {
	id, key  []byte
	path     string
	name     string
	size     uint64
	started  time.Time
	delivery *delivery
	before   uint64 // how much of the delivery was sent before this file
	server   *fileServer
	// moved is what has arrived there, as far as this PC knows.
	moved uint64
	// How often the phone was asked for a network of its own, and has been looking for this PC in vain.
	rescues, searches int
	// waiting: the phone is locked or busy and starts by itself later, or makes a network.
	waiting bool
	// again tells the phone again where this PC listens.
	again func()
}

type incoming struct {
	id         []byte
	name       string
	size       uint64
	started    time.Time
	server     *fileServer
	file       *os.File
	got, moved uint64
	lost       bool
	// cancelled on the phone
	cancelled bool
	// problem is why it won't come, if there is more to say than that it failed.
	problem           string
	rescues, searches int
	again             func()
	saved             string
}

func newFileSharing() *fileSharing {
	return &fileSharing{send: func(byte, []byte) bool { return false }, phoneName: func() string { return "your phone" },
		onChange: func() {}, onSaved: func(*incoming) {}, onFailed: func(*incoming, byte) {}, addresses: func() []string { return nil }}
}

// activity is for the menu, for example “Receiving film.mp4: 40%”.
func (f *fileSharing) activity() []string {
	i := f.incoming
	if i == nil {
		return nil
	}
	part := uint64(0)
	if i.size > 0 {
		part = i.moved * 100 / i.size
	}
	s := fmt.Sprintf("Receiving %s: %d%%", i.name, part)
	if i.lost {
		s += ", reconnecting"
	}
	return []string{s}
}

func (f *fileSharing) cancelReceiving() {
	if f.incoming != nil {
		f.finishIn(f.incoming, false, fileCancelled)
	}
}

// PC to phone

func (f *fileSharing) deliver(d *delivery) {
	d.cancel = func() {
		if d.state.isOver() {
			return
		}
		d.become(cancelled, "")
		f.dropQueued(d)
		if o := f.outgoing; o != nil && o.delivery == d {
			f.finishOut(o, "", false, fileCancelled)
		}
	}
	for i, p := range d.files {
		f.queue = append(f.queue, queued{p, d.sizes[i], d})
	}
	f.next()
}

func (f *fileSharing) dropQueued(d *delivery) {
	var left []queued
	for _, q := range f.queue {
		if q.delivery != d {
			left = append(left, q)
		}
	}
	f.queue = left
}

func (f *fileSharing) next() {
	if f.outgoing != nil || len(f.queue) == 0 {
		return
	}
	q := f.queue[0]
	f.queue = f.queue[1:]
	d := q.delivery
	file, err := os.Open(q.path)
	var info os.FileInfo
	if err == nil {
		info, err = file.Stat()
	}
	if err != nil || info.IsDir() {
		if file != nil {
			file.Close()
		}
		f.dropQueued(d)
		d.become(failed, "Relay can’t open “"+filepath.Base(q.path)+"”.")
		f.next()
		return
	}
	o := &outgoing{id: random(4), key: random(32), path: q.path, name: safeName(filepath.Base(q.path)), size: uint64(info.Size()),
		started: time.Now(), delivery: d, before: d.done, again: func() {}}
	f.outgoing = o
	s := newFileServer(o.id, o.key, o.size, file, nil, nil)
	o.server = s
	s.onProgress = sparingly(50*time.Millisecond, func(n uint64) {
		onMain(func() {
			if f.outgoing == o {
				o.moved, o.searches = n, 0
				d.progress(o.before+n, false)
			}
		})
	})
	s.onEnd = func(problem error) {
		onMain(func() {
			if problem == nil {
				f.finishOut(o, "", true, 0)
				return
			}
			// The phone's own reason, for example that it was cancelled there, may still be on its way.
			after(1500*time.Millisecond, func() { f.finishOut(o, "“"+o.name+"” wasn’t sent. Try again.", false, fileFailed) })
		})
	}
	s.onClosed = func() { file.Close() }
	s.listen(func(port uint16) {
		onMain(func() {
			if f.outgoing != o {
				return
			}
			offer := join(o.id, be64(o.size), o.key, []byte(o.name))
			if !f.send(inFile, offer) || !f.send(inPlace, join(o.id, f.place(port))) {
				f.finishOut(o, capitalized(f.phoneName())+" isn’t connected. Try again when it’s nearby.", false, fileFailed)
				return
			}
			// This PC's address may change meanwhile, for example on another network.
			o.again = func() { f.send(inPlace, join(o.id, f.place(port))) }
			f.expectStart(o)
		})
	})
	s.onLost = func() {
		onMain(func() {
			if f.outgoing != o {
				return
			}
			d.progress(o.before+o.moved, true)
			o.again()
			o.searches++
			if o.searches == 3 && o.rescues < 3 {
				o.rescues++
				f.connectDirectly(o.id, func(bool) {
					o.searches = 0
					if f.outgoing == o {
						o.again()
					}
				})
			}
		})
	}
}

func (f *fileSharing) expectStart(o *outgoing) {
	o.waiting = false
	after(30*time.Second, func() {
		if f.outgoing == o && !o.server.started() && !o.waiting {
			f.finishOut(o, capitalized(f.phoneName())+" didn’t answer. Try again.", false, fileFailed)
		}
	})
}

// unreachableOut: the phone can't reach this PC.
func (f *fileSharing) unreachableOut(o *outgoing) {
	giveUp := func() {
		why := f.hint
		if why == "" {
			why = advice(3, f.phoneName())
		}
		f.finishOut(o, why, false, fileFailed)
	}
	if o.rescues > 0 {
		giveUp()
		return
	}
	o.rescues, o.waiting = 1, true
	o.delivery.become(waiting, "Connecting directly to "+f.phoneName()+"…")
	f.connectDirectly(o.id, func(ok bool) {
		if f.outgoing != o {
			return
		}
		if !ok {
			giveUp()
			return
		}
		o.again()
		f.expectStart(o)
	})
}

// A network of the phone's own

// connectDirectly: the two share no network, or lost the one they had. Tells whether they are now on the phone's.
func (f *fileSharing) connectDirectly(id []byte, then func(bool)) {
	f.hint = ""
	if f.asked != nil || f.direct == nil || !f.send(inNetwork, join(id, []byte{1})) {
		then(false)
		return
	}
	q := &question{id, then}
	f.asked = q
	after(14*time.Second, func() {
		if f.asked == q {
			f.asked = nil
			then(false)
		}
	})
}

// network is the phone's answer: `id | result`, and with result 0 also the network's name and password on two lines.
func (f *fileSharing) network(id, p []byte) {
	q := f.asked
	if q == nil || !bytes.Equal(q.id, id) {
		return
	}
	f.asked = nil
	f.hint = ""
	name, password, both := strings.Cut(string(p[1:]), "\n")
	if p[0] != 0 || !both {
		note("the phone's network: result %d", p[0])
		f.hint = advice(p[0], f.phoneName())
		q.then(false)
		return
	}
	f.direct.join(name, password, func(ok bool) {
		if !ok {
			f.endDirect()
		}
		q.then(ok)
	})
}

// leaveSoon: both go back to their usual networks once nothing has followed for a moment.
func (f *fileSharing) leaveSoon() {
	f.idle++
	turn := f.idle
	if f.outgoing != nil || f.incoming != nil || f.direct == nil {
		return
	}
	after(6*time.Second, func() {
		if f.idle == turn && f.outgoing == nil && f.incoming == nil && f.direct.joined() {
			f.direct.leave()
			f.endDirect()
		}
	})
}

// endDirect: the phone's own network is no longer needed.
func (f *fileSharing) endDirect() { f.send(inNetwork, make([]byte, 5)) }

// advice says what the user can do when the two share no network. The number is what the phone said about one of its own.
func advice(result byte, phone string) string {
	switch result {
	case 1:
		return "To send without a shared Wi-Fi, turn on “Fast without shared Wi-Fi” in Relay on " + phone + "."
	case 2:
		return "Turn on Wi-Fi on " + phone + " to send files. It doesn’t have to be connected."
	case 4:
		return "Connect this PC to " + phone + "’s hotspot, or turn the hotspot off, and try again."
	}
	return "Couldn’t connect to " + phone + ". Join the same Wi-Fi on both and try again."
}

func (f *fileSharing) finishOut(o *outgoing, problem string, ok bool, result byte) {
	if f.outgoing != o {
		return
	}
	f.outgoing = nil
	note("file to phone: sent %v, %d KB in %v", ok, o.size>>10, time.Since(o.started).Round(time.Millisecond))
	d := o.delivery
	if ok {
		d.done += o.size
		d.progress(d.done, false)
		more := false
		for _, q := range f.queue {
			more = more || q.delivery == d
		}
		if !more {
			d.become(sent, "")
		}
	} else {
		o.server.cancel()
		f.send(inFileResult, join(o.id, []byte{result}))
		// What stopped this file would stop the others, too.
		f.dropQueued(d)
		if problem == "" {
			problem = "It was cancelled on " + f.phoneName() + "."
		}
		d.become(failed, problem)
	}
	f.leaveSoon()
	f.next()
}

// Phone to PC

var leftover = regexp.MustCompile(`^\.relay-[0-9a-f]{8}\.part$`)

func (f *fileSharing) offered(p []byte) {
	id, size, key := bytes.Clone(p[:4]), binary.BigEndian.Uint64(p[4:]), bytes.Clone(p[12:44])
	if f.incoming != nil {
		f.finishIn(f.incoming, false, fileFailed)
	}
	i := &incoming{id: id, name: safeName(string(p[44:])), size: size, started: time.Now(), again: func() {}}
	f.incoming = i
	f.onChange()
	go func() {
		// Left behind if Relay was closed in the middle of a file. Only one arrives at a time.
		clearLeftovers(leftover, 0)
		room := hasRoom(size)
		var file *os.File
		var err error
		if room {
			file, err = createHidden(".relay-" + hex.EncodeToString(id) + ".part")
		}
		onMain(func() {
			switch {
			case f.incoming != i:
				if file != nil {
					file.Close()
					os.Remove(file.Name())
				}
			case !room:
				f.finishIn(i, false, fileFull)
			case err != nil:
				note("cannot save in Downloads: %v", err)
				f.finishIn(i, false, fileFailed)
			default:
				i.file = file
				f.listenFor(i, key)
			}
		})
	}()
}

func (f *fileSharing) listenFor(i *incoming, key []byte) {
	s := newFileServer(i.id, key, i.size, i.file, func() (err error) {
		if err = i.file.Close(); err == nil {
			i.saved, err = keepFile(i.file.Name(), i.name)
		}
		return err
	}, nil)
	i.server = s
	s.onProgress = sparingly(100*time.Millisecond, func(n uint64) {
		onMain(func() {
			i.moved, i.lost, i.searches = n, false, 0
			f.onChange()
		})
	})
	s.onEnd = func(problem error) {
		onMain(func() {
			if i.got == 0 {
				f.finishIn(i, problem == nil, fileFailed)
			}
		})
	}
	s.onLost = func() {
		onMain(func() {
			if f.incoming != i {
				return
			}
			i.lost = true
			f.onChange()
			i.again()
			i.searches++
			if i.searches == 3 && i.rescues < 3 {
				i.rescues++
				f.connectDirectly(i.id, func(bool) {
					i.searches = 0
					i.again()
				})
			}
		})
	}
	s.listen(func(port uint16) {
		onMain(func() {
			i.again = func() {
				if f.incoming == i {
					f.send(inPlace, join(i.id, f.place(port)))
				}
			}
			i.again()
		})
	})
}

// unreachableIn: the phone can't reach this PC and waits for a network, or for the word that there is none. Relay 2.8 and older then
// uses Bluetooth.
func (f *fileSharing) unreachableIn(i *incoming) {
	none := func() { f.send(inFileResult, join(i.id, []byte{fileNoNetwork})) }
	if i.rescues > 0 {
		none()
		return
	}
	i.rescues = 1
	f.connectDirectly(i.id, func(ok bool) {
		if f.incoming != i {
			return
		}
		if ok {
			i.again()
		} else {
			none()
		}
	})
}

// part: from a phone with Relay 2.8 or older, which sends a file in parts over Bluetooth when there is no other way.
func (f *fileSharing) part(i *incoming, b []byte) {
	if i.file == nil {
		return
	}
	i.got += uint64(len(b))
	i.moved = i.got
	f.onChange()
	if i.got > i.size {
		f.finishIn(i, false, fileFailed)
		return
	}
	if _, err := i.file.Write(b); err != nil {
		f.finishIn(i, false, fileFailed)
		return
	}
	if i.got < i.size {
		return
	}
	err := i.file.Close()
	if err == nil {
		i.saved, err = keepFile(i.file.Name(), i.name)
	}
	if err == nil {
		f.send(inFileResult, join(i.id, []byte{fileReceived}))
	}
	f.finishIn(i, err == nil, fileFailed)
}

func (f *fileSharing) finishIn(i *incoming, ok bool, result byte) {
	if f.incoming != i {
		return
	}
	f.incoming = nil
	over := ""
	if i.got > 0 {
		over = " over Bluetooth"
	}
	note("file from phone: saved %v, %d KB in %v%s", ok, i.size>>10, time.Since(i.started).Round(time.Millisecond), over)
	// Also after a direct transfer, in case the connection broke just before the phone heard it.
	if ok {
		result = fileReceived
	}
	if i.got == 0 || !ok {
		f.send(inFileResult, join(i.id, []byte{result}))
	}
	if i.server != nil && (!ok || i.got > 0) {
		i.server.cancel()
	}
	if !ok && i.file != nil {
		i.file.Close()
		os.Remove(i.file.Name())
	}
	f.leaveSoon()
	f.onChange()
	switch {
	case ok:
		f.onSaved(i)
	case i.cancelled:
		f.onFailed(i, fileCancelled)
	default:
		f.onFailed(i, result)
	}
}

// Messages from the phone

func (f *fileSharing) onMessage(kind byte, p []byte) {
	if len(p) < 4 {
		return
	}
	id, o, i := p[:4], f.outgoing, f.incoming
	if o != nil && !bytes.Equal(o.id, id) {
		o = nil
	}
	if i != nil && !bytes.Equal(i.id, id) {
		i = nil
	}
	switch {
	case kind == inFile && len(p) >= 44:
		f.offered(p)
	case kind == inFilePart && i != nil && i.server != nil && !i.server.started():
		f.part(i, p[4:])
	case kind == inNetworkIs && len(p) >= 5:
		f.network(id, p[4:])
	case kind == inFileResult && len(p) == 5:
		phone := capitalized(f.phoneName())
		if o != nil {
			switch p[4] {
			case fileReceived:
				o.server.confirmed()
			case fileLocked:
				o.waiting = true
				o.delivery.become(waiting, "Unlock "+f.phoneName()+" to start.")
			case fileWaiting:
				o.waiting = true
				o.delivery.become(waiting, phone+" is receiving something else first.")
			case fileNoNetwork:
				f.unreachableOut(o)
			case fileFull:
				f.finishOut(o, phone+" doesn’t have enough space for “"+o.name+"”.", false, fileFailed)
			case fileCancelled:
				f.finishOut(o, "", false, fileFailed)
			case fileFailed:
				f.finishOut(o, phone+" couldn’t save “"+o.name+"”.", false, fileFailed)
			}
		}
		if i != nil {
			switch p[4] {
			case fileNoNetwork:
				f.unreachableIn(i)
			case fileFailed, fileCancelled:
				i.cancelled = p[4] == fileCancelled
				if i.rescues > 0 && i.moved == 0 {
					i.problem = f.hint
				}
				f.finishIn(i, false, fileFailed)
			}
		}
	}
}

// disconnected: Bluetooth is gone. A direct transfer that has started carries on without it.
func (f *fileSharing) disconnected() {
	if q := f.asked; q != nil {
		f.asked = nil
		q.then(false)
	}
	if o := f.outgoing; o != nil && !o.server.started() {
		f.finishOut(o, "The connection to "+f.phoneName()+" was lost, so “"+o.name+"” wasn’t sent. Try again.", false, fileFailed)
	}
	if i := f.incoming; i != nil && (i.server == nil || !i.server.started()) {
		note("Bluetooth ended after %d KB of a file", i.got>>10)
		i.problem = "The connection to " + f.phoneName() + " was lost, so “" + i.name + "” didn’t arrive. Try again."
		f.finishIn(i, false, fileFailed)
	}
}

// place is where the phone can reach this PC: the port and its addresses.
func (f *fileSharing) place(port uint16) []byte {
	a := f.addresses()
	return join(be16(int(port)), []byte(strings.Join(a[:min(4, len(a))], ",")))
}

// Downloads

// downloads is the folder for files that arrive.
var downloads = func() string {
	home, _ := os.UserHomeDir()
	return filepath.Join(home, "Downloads")
}

func hasRoom(size uint64) bool {
	free, err := freeSpace(downloads())
	return err != nil || free > spareRoom && size <= free-spareRoom
}

// clearLeftovers removes unfinished files that nobody has touched for a while.
func clearLeftovers(named *regexp.Regexp, untouched time.Duration) {
	all, _ := os.ReadDir(downloads())
	for _, e := range all {
		if !named.MatchString(e.Name()) {
			continue
		}
		if info, err := e.Info(); err == nil && time.Since(info.ModTime()) >= untouched {
			os.Remove(filepath.Join(downloads(), e.Name()))
		}
	}
}

// createHidden starts a file in Downloads that shows only once it is complete.
func createHidden(name string) (*os.File, error) {
	path := filepath.Join(downloads(), name)
	os.MkdirAll(downloads(), 0o755)
	f, err := os.OpenFile(path, os.O_RDWR|os.O_CREATE|os.O_TRUNC, 0o600)
	if err == nil {
		setHidden(path, true)
	}
	return f, err
}

// keepFile gives a finished file its name, or “name (2)” if that is taken, and marks it as coming from elsewhere, as browsers do.
func keepFile(temporary, name string) (string, error) {
	end := filepath.Ext(name)
	markForeign(temporary)
	setHidden(temporary, false)
	for n := 1; n < 1000; n++ {
		to := name
		if n > 1 {
			to = fmt.Sprintf("%s (%d)%s", strings.TrimSuffix(name, end), n, end)
		}
		path := filepath.Join(filepath.Dir(temporary), to)
		err := moveNew(temporary, path)
		if err == nil {
			return path, nil
		}
		if _, there := os.Lstat(path); there != nil {
			return "", err // the name is free, so something else is wrong
		}
	}
	return "", errBadData
}
