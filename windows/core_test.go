package main

import (
	"bytes"
	"errors"
	"fmt"
	"net"
	"os"
	"path/filepath"
	"reflect"
	"runtime"
	"slices"
	"strings"
	"sync"
	"sync/atomic"
	"testing"
	"time"
)

func TestLink(t *testing.T) {
	t.Parallel()
	r := newRig(t)
	r.command("ALLOW 0")
	r.link.startPairing()
	r.settle()
	check(t, "phone refuses pairing unless its pairing screen is open", r.notReady == 1 && r.pcCode == "")
	r.command("ALLOW 1")
	r.link.startPairing()
	r.settle()
	check(t, "both show the same 6-digit code", len(r.pcCode) == 6 && r.pcCode == r.phoneCode)
	r.link.confirmPairing(true)
	r.settle()
	check(t, "the PC waits until the phone confirms too", !r.link.secure && r.notReady == 2)
	r.command("CONFIRM 1")
	r.connect()
	check(t, "each device learns the other's name", r.gotPhoneName == "Sam's Pixel" && r.gotPCName == "Sam’s Laptop")
	check(t, "connected after both confirm", r.link.secure && r.phoneSecure() && r.ended != nil && *r.ended)

	mixed := "আমার সোনার বাংলা 👨‍👩‍👧 “quotes”\n\ttabs\r\nend"
	r.pcCopies(mixed)
	check(t, "PC to phone, Bengali, emoji and line breaks", r.phoneClip == mixed)
	r.phoneCopies("ফোন থেকে 📋")
	check(t, "phone to PC", r.pcClip == "ফোন থেকে 📋")
	r.pcClip, r.phoneClip = "", ""
	r.phoneCopies("ফোন থেকে 📋")
	r.pcCopies("ফোন থেকে 📋")
	check(t, "no echo or loop", r.pcClip == "" && r.phoneClip == "")
	big := strings.Repeat("0123456789abcdeঅ", 6000)
	r.pcCopies(big)
	check(t, "large text to phone", r.phoneClip == big)
	r.phoneCopies(big + "!")
	check(t, "large text to PC", r.pcClip == big+"!")

	r.phoneClip = ""
	r.phoneCopies("text")
	r.pcClip = ""
	r.phoneGetsCode("482913")
	check(t, "login code reaches the PC, phone clipboard untouched", r.gotCode == "482913" && r.pcClip == "" && r.phoneClip == "")
	r.phoneCopies("text")
	check(t, "copying the same text again after a code still arrives", r.pcClip == "text")
	r.gotCode = ""
	r.disconnect()
	r.connect()
	check(t, "a delivered code is not sent twice", r.gotCode == "")
	r.disconnect()
	r.phoneGetsCode("7741")
	r.connect()
	check(t, "code received while apart arrives on reconnect", r.gotCode == "7741")
	r.disconnect()
	r.gotCode = ""
	r.phoneGetsCode("1111")
	pause()
	r.pcCopies("newer than code")
	r.connect()
	check(t, "a newer PC copy is not replaced by an older code", r.gotCode == "")
	r.command("STATUS 42 1 0")
	r.settle()
	check(t, "battery level reaches the PC", reflect.DeepEqual(r.status, []any{42, true, false}))
	seen := r.statusCount
	r.command("STATUS 42 1 0")
	r.settle()
	check(t, "unchanged battery level is not sent again", r.statusCount == seen)
	r.status = nil
	r.disconnect()
	r.connect()
	check(t, "battery level is sent on connecting", reflect.DeepEqual(r.status, []any{42, true, false}))
	r.command("FINDABLE 1")
	r.settle()
	r.command("FINDABLE 0")
	r.settle()
	check(t, "phone can ask the PC to be findable", slices.Equal(r.findable, []bool{true, false}))
	r.link.ring(true)
	r.settle()
	r.link.ring(false)
	r.settle()
	check(t, "ring starts and stops", slices.Equal(r.rang, []string{"true", "false"}))
	r.disconnect()
	r.link.ring(true)
	r.settle()
	r.connect()
	check(t, "no late ringing after reconnecting", len(r.rang) == 2)

	r.disconnect()
	r.phoneClip = ""
	r.pcCopies("copied while apart")
	r.connect()
	check(t, "PC copy made while apart arrives on reconnect", r.phoneClip == "copied while apart")
	r.disconnect()
	r.phoneCopies("older, phone")
	pause()
	r.pcCopies("newer, PC")
	r.pcClip, r.phoneClip = "", ""
	r.connect()
	check(t, "newest wins (PC)", r.phoneClip == "newer, PC" && r.pcClip == "")
	r.disconnect()
	r.pcCopies("older, PC")
	pause()
	r.phoneCopies("newer, phone")
	r.pcClip, r.phoneClip = "", ""
	r.connect()
	check(t, "newest wins (phone)", r.pcClip == "newer, phone" && r.phoneClip == "")

	r.phoneCopies("quick 0")
	r.pcCopies("quick 0")
	for i := range 40 {
		r.phoneCopies(fmt.Sprint("quick ", i+1))
	}
	check(t, "copies made right after each other all arrive (phone)", r.pcClip == "quick 40")
	for i := range 40 {
		r.pcCopies(fmt.Sprint("quick ", i+41))
	}
	check(t, "copies made right after each other all arrive (PC)", r.phoneClip == "quick 80")

	shot, shot2, small := picture(150_000, 1), picture(90_000, 2), picture(500, 3)
	r.phoneSends(shot)
	check(t, "picture isn't complete after one part", r.pcPicture == nil)
	r.more(12)
	check(t, "picture reaches the PC whole", bytes.Equal(r.pcPicture, shot) && slices.Equal(r.delivered, []string{"phone 150000"}))
	r.pcSends(shot2)
	r.more(12)
	check(t, "picture reaches the phone whole", bytes.Equal(r.phonePicture, shot2) && r.delivered[len(r.delivered)-1] == "pc 90000")
	r.pcSends(small)
	check(t, "a small picture goes in one part", bytes.Equal(r.phonePicture, small))
	r.pcPicture = nil
	r.phoneSends(shot)
	r.more(2)
	r.command("STATUS 7 0 0")
	r.settle()
	check(t, "other messages pass during a picture", reflect.DeepEqual(r.status, []any{7, false, false}) && r.pcPicture == nil)
	r.more(12)
	check(t, "the picture still arrives after them", bytes.Equal(r.pcPicture, shot))
	r.pcPicture = nil
	r.phoneSends(shot2)
	r.more(1)
	r.phoneCopies("newer than picture")
	r.more(12)
	check(t, "a newer copy replaces a picture on its way", r.pcPicture == nil && r.pcClip == "newer than picture")
	r.phoneSends(shot2)
	r.more(1)
	pause()
	r.pcCopies("newer on PC")
	r.more(12)
	check(t, "a newer copy on the other device wins too", r.pcPicture == nil && r.phoneClip == "newer on PC")
	r.phoneSends(shot)
	r.more(3)
	r.disconnect()
	r.connect()
	r.more(12)
	check(t, "an interrupted picture is sent again on reconnecting", bytes.Equal(r.pcPicture, shot))
	r.pcPicture = nil
	r.disconnect()
	r.connect()
	r.more(3)
	check(t, "a delivered picture is not sent twice", r.pcPicture == nil)
	r.command("SHARE " + tohex(shot))
	r.more(12)
	check(t, "a picture shared on purpose is sent again", bytes.Equal(r.pcPicture, shot))
	r.phoneCopies("after pictures")
	check(t, "text still works after pictures", r.pcClip == "after pictures")

	r.command("FILEMSG 12 0a0b0c0d")
	r.settle()
	check(t, "file messages reach the PC", r.fileKind == 12 && bytes.Equal(r.fileBody, []byte{10, 11, 12, 13}))
	ok := r.link.sendFileMessage(13, []byte{1, 2})
	r.settle()
	check(t, "file messages reach the phone", ok && r.phoneFileMessage == "13 0102")
	r.pcClip = ""
	before := len(r.recorded)
	r.phoneCopies("secret text")
	sealed := r.recorded[before]
	check(t, "text is not readable on the air", !bytes.Contains(sealed, []byte("secret")))
	r.pcClip = ""
	r.link.onMessage(sealed)
	r.settle()
	check(t, "replayed message is rejected", r.pcClip == "" && r.authFailed == 1 && !r.link.secure)
	r.disconnect()
	r.connect()
	r.pcClip = ""
	r.tamper = func(b []byte) []byte { b = bytes.Clone(b); b[len(b)-1] ^= 1; return b }
	r.phoneCopies("tampered")
	r.tamper = nil
	check(t, "altered message is rejected", r.pcClip == "" && r.authFailed == 2)
	r.disconnect()
	r.connect()
	check(t, "recovers and delivers it after reconnecting", r.link.secure && r.pcClip == "tampered")
	r.disconnect()
	r.command("BADKEY")
	r.connect()
	check(t, "a phone with the wrong key is refused", !r.link.secure && !r.phoneSecure())

	r.disconnect()
	r.pcCode, r.phoneCode, r.ended = "", "", nil
	r.link.startPairing()
	r.settle()
	r.link.confirmPairing(true)
	r.settle()
	r.command("CONFIRM 0")
	check(t, "phone saying “different” cancels pairing on the PC", r.ended != nil && !*r.ended && r.key == nil)

	one := picture(1000, 0)
	var f joiner
	var whole []byte
	for _, p := range split(one, 20) {
		if m := f.add(p); m != nil {
			whole = m
		}
	}
	check(t, "splitting and joining packets", bytes.Equal(whole, one))
}

func pause() { time.Sleep(40 * time.Millisecond) }

func picture(n, seed int) []byte {
	b := make([]byte, n)
	for i := range b {
		b[i] = byte(i*31 + i>>8 + seed)
	}
	return b
}

// Files: the PC's real server against the phone's real client, over a local connection.

type mover struct {
	t           *testing.T
	r           *rig
	a, b        string
	id, key     []byte
	connections int
	// What the sender showed as sent: how much of it wasn't there yet at most, what it showed last, and in how many steps.
	ahead, last, steps int
}

func newMover(t *testing.T) *mover {
	d := t.TempDir()
	return &mover{t: t, r: newRig(t), a: filepath.Join(d, "a"), b: filepath.Join(d, "b"), id: random(4), key: random(32)}
}

type options struct {
	size     int
	phoneKey []byte
	network  string
	before   func(port uint16)
}

type moved struct {
	phone    string
	pc, same bool
}

func (m *mover) move(content []byte, toPC bool, o options) moved {
	os.WriteFile(m.a, content, 0o600)
	os.WriteFile(m.b, nil, 0o600)
	size, key, network := len(content), m.key, "good"
	if o.size > 0 {
		size = o.size
	}
	if o.phoneKey != nil {
		key = o.phoneKey
	}
	if o.network != "" {
		network = o.network
	}
	saved := 0
	var save func() error
	var file *os.File
	if toPC {
		file, _ = os.OpenFile(m.b, os.O_RDWR, 0)
		save = func() error { saved++; return nil }
	} else {
		file, _ = os.Open(m.a)
	}
	s := newFileServer(m.id, m.key, uint64(size), file, save, nil)
	s.patience = 2 * time.Second
	over, closed, port := make(chan error, 1), make(chan struct{}), make(chan uint16, 1)
	s.onEnd = func(err error) { over <- err }
	s.onClosed = func() { close(closed) }
	var mu sync.Mutex
	ahead, last, steps := 0, 0, 0
	s.onProgress = func(n uint64) {
		info, _ := os.Stat(m.b)
		mu.Lock()
		defer mu.Unlock()
		ahead = max(ahead, int(n)-int(info.Size()))
		if int(n) > last {
			steps++
		}
		last = int(n)
	}
	s.listen(func(p uint16) { port <- p })
	at := <-port
	if o.before != nil {
		o.before(at)
	}
	what, path := "GET", m.b
	if toPC {
		what, path = "PUT", m.a
	}
	said := m.r.command(fmt.Sprintf("%s %d %s %s %d %s %s %s", what, at, tohex(m.id), tohex(key), len(content), path, network, m.b))
	m.connections = 0
	var numbers [3]int
	for _, l := range said {
		fmt.Sscanf(l, "CONNECTIONS %d", &m.connections)
		fmt.Sscanf(l, "SHOWN %d %d %d", &numbers[0], &numbers[1], &numbers[2])
	}
	wait := 5 * time.Second
	if o.phoneKey != nil {
		wait = 300 * time.Millisecond
	}
	var problem error
	select {
	case problem = <-over:
	case <-time.After(wait):
		s.cancel()
		problem = <-over
	}
	select {
	case <-closed:
	case <-time.After(8 * time.Second):
		m.t.Error("FAIL nothing listens after the end")
	}
	file.Close()
	mu.Lock()
	m.ahead, m.last, m.steps = ahead, last, steps
	mu.Unlock()
	if toPC {
		m.ahead, m.last, m.steps = numbers[0], numbers[1], numbers[2]
	}
	got, _ := os.ReadFile(m.b)
	if saved > 1 {
		m.t.Error("FAIL a file is saved only once")
	}
	phone := "?"
	if len(said) > 0 {
		phone = said[0]
	}
	return moved{phone, problem == nil && (saved == 1 || !toPC), bytes.Equal(got, content)}
}

var fine = moved{"OK", true, true}

func film(n, k int) []byte {
	b := make([]byte, n)
	for i := range b {
		b[i] = byte(i*k + i>>10)
	}
	return b
}

func (m *mover) large(network string, long []byte) {
	for _, toPC := range []bool{true, false} {
		got := m.move(long, toPC, options{network: network})
		want := m.connections > 8
		if network == "good" {
			want = m.connections == map[bool]int{true: 3, false: 1}[toPC]
		}
		check(m.t, fmt.Sprintf("a large file arrives whole, to the PC: %v, network %s, %d connections, %+v", toPC, network, m.connections, got), got == fine && want)
	}
}

func TestDifficultFiles(t *testing.T) {
	long := film(30_000_001, 13)
	for _, n := range []string{"cut", "freeze"} {
		t.Run(n, func(t *testing.T) {
			t.Parallel()
			newMover(t).large(n, long)
		})
	}
}

func TestFiles(t *testing.T) {
	t.Parallel()
	m, film3, long := newMover(t), film(3_000_001, 7), film(30_000_001, 13)
	for what, data := range map[string][]byte{"a file": film3, "an empty file": {}, "exactly one block": film3[:maxBlock]} {
		check(t, what+" reaches the PC whole", m.move(data, true, options{}) == fine)
		check(t, what+" reaches the phone whole", m.move(data, false, options{}) == fine)
	}
	// The first file after the phone's app has started, when the phone is slower than the PC's answer.
	fresh := make([]*mover, 6)
	for i := range fresh {
		fresh[i] = newMover(t)
	}
	var wait sync.WaitGroup
	var bad atomic.Int32
	for _, one := range fresh {
		wait.Go(func() {
			if one.move([]byte("x"), true, options{}) != fine {
				bad.Add(1)
			}
		})
	}
	wait.Wait()
	check(t, "the phone hears that a tiny file has arrived", bad.Load() == 0)
	for _, toPC := range []bool{true, false} {
		slow := m.move(film3, toPC, options{network: "slow"})
		check(t, fmt.Sprintf("what is shown as sent is already there, to the PC: %v, %d %d %d", toPC, m.ahead, m.last, m.steps),
			slow == fine && m.ahead <= 0 && m.steps >= 10 && m.last >= len(film3)*9/10)
		check(t, "a file arrives if the other side has an older Relay", m.move(film3, toPC, options{network: "old"}) == fine && m.connections == 2)
	}
	m.large("good", long)
	check(t, "a PC that can't be reached is reported at once", m.move(film3, true, options{phoneKey: m.key, network: "nowhere"}).phone == "NONE")
	for _, c := range [][2]int{{0, 1}, {1, 3}, {131072, 3}, {30_000_001, 3}, {400_000, 8}} {
		p, at := splitFile(uint64(c[0]), c[1]), uint64(0)
		fit := len(p) == c[1]
		for _, x := range p {
			fit = fit && x.from == at
			at += x.size
		}
		check(t, fmt.Sprintf("parts of %d bytes in %d fit together", c[0], c[1]), fit && at == uint64(c[0]))
	}
	stranger := m.move(film3, true, options{phoneKey: random(32)})
	check(t, "a device without the key can't send a file", stranger == moved{"ERR", false, false})
	thief := m.move(film3, false, options{phoneKey: random(32)})
	info, _ := os.Stat(m.b)
	check(t, "a device without the key gets nothing", thief.phone == "ERR" && !thief.pc && info.Size() == 0)
	disturbed := m.move(film3, true, options{before: func(port uint16) {
		for range 3 {
			c, err := net.Dial("tcp", fmt.Sprint("127.0.0.1:", port))
			if err == nil {
				c.Write(bytes.Repeat([]byte{65}, 64))
				t.Cleanup(func() { c.Close() })
			}
		}
		pause()
	}})
	check(t, "strangers connecting first don't block the phone", disturbed == fine)
	check(t, "a file larger than announced is refused", !m.move(film3, true, options{size: 1000}).pc)
	check(t, "a file shorter than announced is refused", !m.move(film3, true, options{size: 4_000_000}).pc)
	for bad, good := range map[string]string{"../../.zshrc": "_.._.zshrc", ".hidden": "hidden", "a/b:c.txt": "a_b_c.txt", "ছবি ১.jpg": "ছবি ১.jpg", "photo\u202Egpj.app": "photo_gpj.app", "x\ny": "x_y"} {
		phone := strings.TrimPrefix(m.r.command("NAME_OF " + tohex([]byte(bad)))[0], "SAFE ")
		check(t, fmt.Sprintf("safe file name for %q", bad), safeName(bad) == good && string(unhex(phone)) == good)
	}
	for bad, good := range map[string]string{"": "File", "...": "File", "CON": "_CON", "nul.txt": "_nul.txt", "com1.tar.gz": "_com1.tar.gz", "console.log": "console.log",
		`..\..\a.exe`: "_.._a.exe", "a.txt. . ": "a.txt", "what?.txt": "what_.txt", "a.txt:stream": "a.txt_stream", strings.Repeat("x", 300) + ".jpeg": strings.Repeat("x", 115) + ".jpeg"} {
		check(t, fmt.Sprintf("a name that Windows accepts for %.30q", bad), safeName(bad) == good)
	}
}

// Phones this PC is not paired with, sending

func TestFromPhones(t *testing.T) {
	t.Parallel()
	r, folder, long := newRig(t), t.TempDir(), film(30_000_001, 13)
	one, two := filepath.Join(folder, "one.bin"), filepath.Join(folder, "two.txt")
	os.WriteFile(one, long, 0o600)
	os.WriteFile(two, []byte("hello"), 0o600)
	n := newNearbyServer()
	var mu sync.Mutex
	kept, inbox := map[string][]byte{}, map[string][]byte{}
	n.knownKey = func(id []byte) []byte { mu.Lock(); defer mu.Unlock(); return kept[tohex(id)] }
	n.remember = func(id, key []byte, _ string) { mu.Lock(); defer mu.Unlock(); kept[tohex(id)] = key }
	room := true
	n.hasRoom = func(uint64) bool { return room }
	n.create = func(id []byte) (*os.File, error) { return os.Create(filepath.Join(folder, "in-"+tohex(id))) }
	n.keep = func(from, name string) (string, error) {
		b, err := os.ReadFile(from)
		mu.Lock()
		defer mu.Unlock()
		inbox[name] = b
		os.Remove(from)
		return from, err
	}
	n.lostPatience, n.patience = 2*time.Second, 2*time.Second
	answer, respond, stop := byte(answerAccept), true, false
	var asked []*request
	var ended *bool
	quietly := 0
	n.onRequest = func(q *request) {
		asked = append(asked, q)
		q.onEnd = func(_ []string, ok bool) { ended = &ok }
		if respond {
			q.answer(answer)
		}
		if stop {
			after(500*time.Millisecond, func() { q.cancel() })
		}
	}
	n.onArriving = func(q *request) { q.onEnd = func(files []string, _ bool) { quietly += len(files) } }
	port, err := n.start()
	if err != nil {
		t.Fatal(err)
	}
	visit := func(key, network, says string) []string {
		mainly(func() { inbox, asked, ended, quietly = map[string][]byte{}, nil, nil, 0 })
		v := r.command(fmt.Sprintf("NEARBY %d %s %s %s %s %s", port, key, network, says, one, two))
		soon(3*time.Second, func() bool { return len(asked) == 0 || ended != nil })
		time.Sleep(100 * time.Millisecond)
		return v
	}
	last := func(v []string) string {
		if len(v) == 0 {
			return ""
		}
		return v[len(v)-1]
	}
	arrived := func() bool {
		mu.Lock()
		defer mu.Unlock()
		return bytes.Equal(inbox["one.bin"], long) && string(inbox["two.txt"]) == "hello"
	}
	no := func() bool { return ended != nil && !*ended }

	v := visit("-", "good", "yes")
	check(t, fmt.Sprint("a new phone's files arrive once accepted ", v), last(v) == "OK" && arrived() && ended != nil && *ended)
	check(t, "both screens show the same code", len(asked) == 1 && v[0] == "NCODE "+asked[0].code && len(v[0]) == 12)
	check(t, "the PC's user sees who and how much", asked[0].phone == "Sam's Pixel" && asked[0].count == 2 && asked[0].size == 30_000_006)
	check(t, "accepting once keeps no key", len(kept) == 0)
	v = visit("-", "cut", "yes")
	check(t, "a nearby phone's files survive lost connections", last(v) == "OK" && arrived())
	n.lostPatience = 10 * time.Second
	v = visit("-", "late", "yes")
	n.lostPatience = 2 * time.Second
	check(t, "a nearby phone's files arrive although every start fails at first", last(v) == "OK" && arrived())
	answer = answerAlways
	v = visit("-", "good", "yes")
	keep := "-"
	for _, l := range v {
		if s, ok := strings.CutPrefix(l, "KEEP "); ok {
			keep = s
		}
	}
	same := false
	for _, k := range kept {
		same = tohex(k) == keep
	}
	check(t, "an always accepted phone keeps a key", last(v) == "OK" && arrived() && len(kept) == 1 && same)
	answer = answerDecline
	v = visit(keep, "good", "yes")
	check(t, "it is not asked about again, and shows no code", last(v) == "OK" && arrived() && len(asked) == 0 && v[0] == "NCODE null" && quietly == 2)
	for id := range kept {
		kept[id] = random(32)
	}
	v = visit(keep, "good", "yes")
	check(t, "a phone with the wrong key gets nowhere", last(v) == "ERR" && len(inbox) == 0 && len(asked) == 0)
	kept, answer = map[string][]byte{}, answerAccept
	v = visit(keep, "good", "yes")
	check(t, "a PC that forgot the phone asks again, with a code", len(asked) == 1 && len(v[0]) == 12 && last(v) == "OK")
	visit("-", "good", "no")
	check(t, "nothing arrives if the phone's user stops at the code", len(inbox) == 0 && no())
	v = visit("-", "good", "lie")
	check(t, "no more arrives than was agreed to", last(v) == "ERR" && len(inbox) == 0 && no())
	stop = true
	v = visit("-", "good", "watch")
	stop = false
	check(t, "cancelling on the PC reaches the phone", last(v) == "STOPPED true" && len(inbox) == 0 && no())
	v = visit("-", "good", "cancel")
	check(t, "cancelling on the phone ends it on the PC", last(v) == "ERR" && len(inbox) == 0 && no())
	room = false
	v = visit("-", "good", "yes")
	check(t, "a full PC says so without asking", slices.Contains(v, "ANSWER 4") && len(asked) == 0)
	room, respond = true, false
	v = visit("-", "good", "yes")
	check(t, "no answer counts as no", slices.Contains(v, "ANSWER 3") && no() && len(inbox) == 0)
	respond, answer = true, answerDecline
	v = visit("-", "good", "yes")
	check(t, "a declined phone is told", slices.Contains(v, "ANSWER 3") && len(inbox) == 0)
	v = visit("-", "good", "yes")
	check(t, "and can't ask again right away", slices.Contains(v, "ANSWER 5") && len(asked) == 0)
	n.stop()
	check(t, "a stopped PC takes nothing", last(visit("-", "good", "yes")) == "ERR")
	left, _ := filepath.Glob(filepath.Join(folder, "in-*"))
	check(t, "no unfinished files are left", len(left) == 0)
}

// Other phones, as receivers

func TestToPhones(t *testing.T) {
	t.Parallel()
	r, folder, long := newRig(t), t.TempDir(), film(30_000_001, 13)
	one, two, empty := filepath.Join(folder, "one.bin"), filepath.Join(folder, "two.txt"), filepath.Join(folder, "empty.txt")
	os.WriteFile(one, long, 0o600)
	os.WriteFile(two, []byte("hello"), 0o600)
	os.WriteFile(empty, nil, 0o600)
	phone := filepath.Join(folder, "phone")
	os.Mkdir(phone, 0o700)
	at := "127.0.0.1:" + strings.TrimPrefix(r.command("OPEN")[0], "PORT ")
	dial := func() net.Conn { return connectTo([]string{at}, time.Second) }

	type to struct {
		files          []string
		kept           []byte
		phoneKey       string
		answer         int
		network, phone string
		silent         bool
		stop           time.Duration
	}
	var said []string
	var code string
	var trouble error
	var remembered [][]byte
	var progress []uint64
	started := false
	deliver := func(o to) bool {
		old, _ := os.ReadDir(phone)
		for _, f := range old {
			os.Remove(filepath.Join(phone, f.Name()))
		}
		if o.files == nil {
			o.files = []string{one, two}
		}
		for p, d := range map[*string]string{&o.phoneKey: "-", &o.network: "good", &o.phone: "yes"} {
			if *p == "" {
				*p = d
			}
		}
		o.answer = max(o.answer, 1)
		var sizes []uint64
		for _, f := range o.files {
			size := uint64(5)
			if info, err := os.Stat(f); err == nil {
				size = uint64(info.Size())
			}
			sizes = append(sizes, size)
		}
		lines, over := make(chan []string, 1), make(chan error, 1)
		go func() {
			lines <- r.command(fmt.Sprintf("HOST %s %d %s %s %s", o.phoneKey, o.answer, o.network, o.phone, phone))
		}()
		var mu sync.Mutex
		mainly(func() {
			code, remembered, progress, started = "", nil, nil, false
			v := newPhoneVisit(o.files, sizes, o.kept, "Sam’s PC\u202E", dial)
			v.patience, v.lostPatience = time.Second, 3*time.Second
			v.onCode = func(c string) {
				if code = c; !o.silent {
					v.confirm()
				}
			}
			v.onStart = func() { started = true }
			v.onProgress = func(n uint64, _ bool) { progress = append(progress, n) }
			v.remember = func(k []byte) { mu.Lock(); remembered = append(remembered, k); mu.Unlock() }
			v.onEnd = func(err error) { over <- err }
			v.start()
			if o.stop > 0 {
				after(o.stop, v.cancel)
			}
		})
		trouble = <-over
		said = <-lines
		return trouble == nil
	}
	onPhone := func(name string) []byte { b, _ := os.ReadFile(filepath.Join(phone, name)); return b }
	whole := func() bool { return bytes.Equal(onPhone("one.bin"), long) && string(onPhone("two.txt")) == "hello" }
	last := func() string { return said[len(said)-1] }

	ok := deliver(to{})
	check(t, fmt.Sprint("files reach another phone once accepted ", said, trouble), ok && last() == "OK" && whole() && started)
	check(t, "both screens show the same code there, too", len(code) == 6 && said[0] == "NCODE "+code)
	check(t, "the phone's user sees who and how much", strings.HasPrefix(said[1], "OFFER 2 30000006 Sam"))
	check(t, "the PC shows how much has arrived, up to everything", progress[len(progress)-1] == 30_000_006 && slices.IsSorted(progress))
	check(t, "a phone that accepts once is not remembered", len(remembered) == 1 && remembered[0] == nil)
	for _, n := range []string{"cut", "freeze", "late"} {
		check(t, "another phone's files survive a network that is "+n, deliver(to{network: n}) && whole())
	}
	check(t, "empty files and many files arrive", deliver(to{files: []string{empty, two, one}}) && whole())
	check(t, "a phone can always accept", deliver(to{answer: 2}) && whole())
	phoneKeeps := ""
	for _, l := range said {
		if s, ok := strings.CutPrefix(l, "KEEP "); ok {
			phoneKeeps = s
		}
	}
	keeps := remembered[0]
	check(t, "both keep the same key", keeps != nil && tohex(keeps) == phoneKeeps)
	check(t, "after that there is no code", deliver(to{kept: keeps, phoneKey: phoneKeeps, silent: true}) && code == "" && said[0] == "NCODE null" && whole())
	check(t, "a phone that forgot this PC asks again, with a code", deliver(to{kept: keeps}) && code != "" && whole() && len(remembered) == 1 && remembered[0] == nil)
	check(t, "nothing is sent unless the PC's user confirms the code", !deliver(to{silent: true}) && errors.Is(trouble, errNotConfirmed) && onPhone("one.bin") == nil)
	for a, why := range map[int]error{3: errDeclined, 4: errFull, 5: errBusy, 6: errLocked} {
		check(t, fmt.Sprint("a phone that says ", why), !deliver(to{answer: a}) && errors.Is(trouble, why) && !started)
	}
	check(t, "cancelling while the phone's user thinks reaches the phone", !deliver(to{phone: "think", stop: 400 * time.Millisecond}) && errors.Is(trouble, errStopped) && last() == "GONE true")
	check(t, "cancelling on the way reaches the phone", !deliver(to{phone: "watch", stop: 600 * time.Millisecond}) && errors.Is(trouble, errStopped) && last() == "STOPPED true")
	check(t, "cancelling on the phone reaches the PC", !deliver(to{phone: "cancel"}) && errors.Is(trouble, errStopped) && onPhone("two.txt") == nil)
	check(t, "a phone that can't save says so", !deliver(to{phone: "fail"}) && errors.Is(trouble, errNotSaved))
	check(t, "a phone that is gone is noticed", !deliver(to{network: "nowhere"}) && errors.Is(trouble, errLost))
	check(t, "a file that disappeared is noticed", !deliver(to{files: []string{two, filepath.Join(folder, "gone.txt")}}) && errors.Is(trouble, errCannotOpen))

	host := func(key string, f func(c *wire)) []string {
		lines := make(chan []string, 1)
		go func() { lines <- r.command(fmt.Sprintf("HOST %s 1 good yes %s", key, phone)) }()
		c := dial()
		f(newWire(c, 2*time.Second))
		defer c.Close()
		return <-lines
	}
	wrong := host(phoneKeeps, func(c *wire) { // it names the right key but has another one
		writeFrame(c, join([]byte("RLP1"), keyID(keeps), make([]byte, 32)))
		c.take(84)
		writeFrame(c, make([]byte, 81))
	})
	check(t, "a PC with the wrong key gets nowhere", slices.Equal(wrong, []string{"ERR"}))
	liar := host("-", func(c *wire) {
		s, err := visitPhone(c, nil)
		if err != nil {
			t.Error(err)
			return
		}
		s.write(join(be16(1), be64(10), []byte("Liar")))
		s.read()
		s.write(join(make([]byte, 4), be64(11), make([]byte, 32), []byte("big.bin")))
	})
	check(t, "a phone takes no more than it was told", liar[len(liar)-1] == "ERR")
}

func TestSettings(t *testing.T) {
	d := t.TempDir()
	s, key := openSettings(d), random(32)
	id := s.get().ID
	s.setPairingKey(key)
	s.keepPhone(senders, "a", key, "Pixel")
	s.keepPhone(receivers, "b", key, "Pixel")
	b, _ := os.ReadFile(filepath.Join(d, "settings.json"))
	again := openSettings(d)
	check(t, "keys are kept", bytes.Equal(again.pairingKey(), key) && bytes.Equal(again.phone(senders, "a"), key) && again.phone(senders, "b") == nil && again.get().ID == id && len(id) == 16)
	if runtime.GOOS == "windows" { // the encryption of the saved keys is Windows's own
		check(t, "but not readable", len(b) > 0 && !bytes.Contains(b, []byte(base64Of(key))))
	}
	again.keepPhone(receivers, "b", nil, "")
	again.setPairingKey(nil)
	third := openSettings(d)
	check(t, "and forgotten", third.pairingKey() == nil && third.phone(receivers, "b") == nil && third.phone(senders, "a") != nil)
	os.WriteFile(filepath.Join(d, "settings.json"), []byte("{broken"), 0o600)
	check(t, "a broken file doesn't stop Relay", len(openSettings(d).get().ID) == 16)
}
