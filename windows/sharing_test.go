package main

import (
	"bytes"
	"encoding/base64"
	"encoding/binary"
	"fmt"
	"os"
	"path/filepath"
	"slices"
	"strings"
	"sync"
	"testing"
	"time"
)

func base64Of(b []byte) string { return base64.StdEncoding.EncodeToString(b) }

// pocket stands for the paired phone's side of sharing files: its real link and its real file code, with a small part of the
// app in between that answers messages as the app does. Used on the main thread.
type pocket struct {
	r, mover *rig
	f        *fileSharing
	folder   string
	reachable, locked,
	offline bool
	network []byte // the answer to a request for a network
	offers  map[string][]byte
	results []string
	parts   map[string][]byte
	asked   int
	saved   []string
	fetched map[string]bool
	one     sync.Mutex
}

func newPocket(t *testing.T) *pocket {
	p := &pocket{r: newRig(t), mover: newRig(t), f: newFileSharing(), folder: t.TempDir(), reachable: true, offers: map[string][]byte{}, parts: map[string][]byte{}, network: []byte{1}, fetched: map[string]bool{}}
	p.r.pair()
	if !p.r.link.secure {
		t.Fatal("not paired")
	}
	p.f.phoneName = func() string { return "Sam's Pixel" }
	p.f.addresses = func() []string { return []string{"127.0.0.1"} }
	p.f.onSaved = func(i *incoming) { p.saved = append(p.saved, i.saved) }
	p.f.send = func(kind byte, body []byte) bool {
		if p.offline || !p.r.link.sendFileMessage(kind, body) {
			return false
		}
		onMain(p.pump)
		return true
	}
	p.r.onFile = p.f.onMessage
	p.r.onPhoneFile = p.message
	return p
}

// pump is Bluetooth: it carries messages, and asks for more when it has room.
func (p *pocket) pump() {
	p.r.settle()
	if p.f.outgoing != nil && p.f.outgoing.slow != nil {
		p.f.sendMore()
	}
	if len(p.r.queue) > 0 {
		onMain(p.pump)
	}
}

func (p *pocket) say(kind byte, body []byte) {
	p.r.command(fmt.Sprintf("FILEMSG %d %s", kind, tohex(body)))
	onMain(p.pump)
}

func (p *pocket) message(kind byte, b []byte) {
	id := tohex(b[:4])
	// The app answers after it has heard everything.
	reply := func(kind byte, body []byte) { onMain(func() { p.say(kind, body) }) }
	switch kind {
	case inFile:
		p.offers[id] = b
		if p.locked {
			reply(inFileResult, join(b[:4], []byte{fileLocked}))
		}
	case inPlace:
		if p.locked || p.offers[id] == nil {
			return
		}
		if !p.reachable {
			reply(inFileResult, join(b[:4], []byte{fileNoNetwork}))
			return
		}
		if !p.fetched[id] {
			p.fetched[id] = true
			o, port := p.offers[id], binary.BigEndian.Uint16(b[4:])
			go func() {
				p.one.Lock()
				defer p.one.Unlock()
				p.mover.command(fmt.Sprintf("GET %d %s %s %d %s good x", port, id, tohex(o[12:44]), binary.BigEndian.Uint64(o[4:]), filepath.Join(p.folder, string(o[44:]))))
			}()
		}
	case inFileResult:
		p.results = append(p.results, fmt.Sprintf("%s %d", id, b[4]))
	case inNetwork:
		if len(b) == 5 && b[4] == 1 {
			p.asked++
			reply(inNetworkIs, join(b[:4], p.network))
		} else {
			p.results = append(p.results, "network over")
		}
	case inFilePart:
		p.parts[id] = append(p.parts[id], b[4:]...)
		if o := p.offers[id]; uint64(len(p.parts[id])) == binary.BigEndian.Uint64(o[4:]) {
			os.WriteFile(filepath.Join(p.folder, string(o[44:])), p.parts[id], 0o600)
			reply(inFileResult, join(b[:4], []byte{fileReceived}))
		}
	}
}

func (p *pocket) deliver(files ...string) *delivery {
	var sizes []uint64
	for _, f := range files {
		info, _ := os.Stat(f)
		sizes = append(sizes, uint64(info.Size()))
	}
	d := newDelivery(files, sizes, "Sam's Pixel")
	mainly(func() { p.f.deliver(d) })
	return d
}

type testNet struct {
	names []string
	in    bool
	works bool
	left  int
}

func (n *testNet) join(name, password string, done func(bool)) {
	n.names = append(n.names, name+" "+password)
	n.in = n.works
	after(50*time.Millisecond, func() { done(n.works) })
}
func (n *testNet) joined() bool { return n.in }
func (n *testNet) leave()       { n.in = false; n.left++ }

func TestSharing(t *testing.T) {
	d := t.TempDir()
	inbox := filepath.Join(d, "Downloads")
	downloads = func() string { return inbox }
	write := func(name string, b []byte) string {
		p := filepath.Join(d, name)
		os.WriteFile(p, b, 0o600)
		return p
	}
	big, small := film(5_000_001, 7), film(40_000, 3)
	one, two, none := write("one.bin", big), write("two.bin", small), write("none.txt", nil)
	over := func(x *delivery) func() bool { return func() bool { return x.state.isOver() } }
	has := func(p *pocket, name string, b []byte) bool {
		got, err := os.ReadFile(filepath.Join(p.folder, name))
		return err == nil && bytes.Equal(got, b)
	}

	t.Run("to the phone", func(t *testing.T) {
		t.Parallel()
		p := newPocket(t)
		x := p.deliver(one, two, none)
		check(t, fmt.Sprint("several files reach the paired phone ", x.state, x.words), soon(20*time.Second, over(x)) && x.state == sent && has(p, "one.bin", big) && has(p, "two.bin", small) && has(p, "none.txt", nil))
		check(t, "and are counted as a whole", x.moved == x.size && x.percent() == 100)

		mainly(func() { p.locked = true })
		x = p.deliver(two)
		check(t, "a locked phone is waited for", soon(5*time.Second, func() bool { return x.state == waiting && x.words == "Unlock Sam's Pixel to start." }))
		mainly(func() { x.cancel() })
		check(t, "and can be given up on", soon(5*time.Second, func() bool {
			return x.state == cancelled && len(p.results) > 0 && strings.HasSuffix(p.results[len(p.results)-1], " 6")
		}))
		mainly(func() { p.locked, p.offline = false, true })
		x = p.deliver(two)
		check(t, "a phone that is away is noticed", soon(5*time.Second, over(x)) && x.state == failed && strings.Contains(x.words, "isn’t connected"))
		mainly(func() { p.offline = false })
	})

	t.Run("without a network", func(t *testing.T) {
		t.Parallel()
		p := newPocket(t)
		mainly(func() { p.reachable = false })
		x := p.deliver(two)
		check(t, "a small file goes over Bluetooth at once", soon(10*time.Second, over(x)) && x.state == sent && has(p, "two.bin", small) && p.asked == 0)
		x = p.deliver(none)
		check(t, "an empty one, too", soon(10*time.Second, over(x)) && x.state == sent && has(p, "none.txt", nil))
		n := &testNet{works: true}
		mainly(func() { p.f.direct = n; p.network = join([]byte{0}, []byte("DIRECT-ab-Relay\nsecret23")) })
		medium := write("medium.bin", film(300_000, 5))
		x = p.deliver(medium)
		soon(5*time.Second, func() bool {
			if len(n.names) > 0 {
				p.reachable = true
			}
			return p.reachable
		})
		check(t, "a larger one uses the phone's own network", soon(10*time.Second, over(x)) && x.state == sent && has(p, "medium.bin", film(300_000, 5)) && slices.Equal(n.names, []string{"DIRECT-ab-Relay secret23"}))
		check(t, "which is left soon after", soon(9*time.Second, func() bool { return n.left == 1 && slices.Contains(p.results, "network over") }))
		mainly(func() { p.reachable, p.network = false, []byte{2} })
		x = p.deliver(medium)
		check(t, "or Bluetooth if there is none, and says what would help", soon(20*time.Second, over(x)) && x.state == sent && x.hint == "To send much faster, turn on Wi-Fi on Sam's Pixel.")
	})

	t.Run("from the phone", func(t *testing.T) {
		t.Parallel()
		p := newPocket(t)
		offer := func(name string, b []byte, reach bool) []byte {
			id, key := random(4), random(32)
			path := write("phone-"+tohex(id), b)
			mainly(func() {
				p.say(inFile, join(id, be64(uint64(len(b))), key, []byte(name)))
				old := p.r.onPhoneFile
				p.r.onPhoneFile = func(kind byte, m []byte) {
					if kind != inPlace || !bytes.Equal(m[:4], id) {
						old(kind, m)
						return
					}
					port := binary.BigEndian.Uint16(m[4:])
					if reach {
						go p.mover.command(fmt.Sprintf("PUT %d %s %s %d %s good %s", port, tohex(id), tohex(key), len(b), path, path))
						return
					}
					onMain(func() { p.say(inFileResult, join(id, []byte{fileNoNetwork})) })
				}
			})
			return id
		}
		saved := func(n int) func() bool { return func() bool { return len(p.saved) == n } }
		offer("photo.jpg", big, true)
		ok := soon(20*time.Second, saved(1))
		got, _ := os.ReadFile(filepath.Join(inbox, "photo.jpg"))
		check(t, "a file from the phone is saved in Downloads", ok && bytes.Equal(got, big))
		offer("photo.jpg", small, true)
		ok = soon(20*time.Second, saved(2))
		got, _ = os.ReadFile(filepath.Join(inbox, "photo (2).jpg"))
		first, _ := os.ReadFile(filepath.Join(inbox, "photo.jpg"))
		check(t, "one with the same name replaces nothing", ok && bytes.Equal(got, small) && bytes.Equal(first, big))

		id := offer("slow.txt", small, false)
		check(t, "without a network the phone is told to use Bluetooth", soon(10*time.Second, func() bool { return slices.Contains(p.results, tohex(id)+" 3") }))
		for at := 0; at < len(small); at += partBytes {
			mainly(func() { p.say(inFilePart, join(id, small[at:min(at+partBytes, len(small))])) })
		}
		ok = soon(10*time.Second, saved(3))
		got, _ = os.ReadFile(filepath.Join(inbox, "slow.txt"))
		check(t, "and the file arrives that way", ok && bytes.Equal(got, small) && soon(time.Second, func() bool { return slices.Contains(p.results, tohex(id)+" 1") }))

		id = offer("never.txt", small, false)
		soon(10*time.Second, func() bool { return slices.Contains(p.results, tohex(id)+" 3") })
		mainly(func() { p.f.cancelReceiving() })
		check(t, "a cancelled file is not kept, and the phone is told", soon(5*time.Second, func() bool { return slices.Contains(p.results, tohex(id)+" 6") && p.f.incoming == nil }))
		id = offer("away.txt", small, false)
		soon(10*time.Second, func() bool { return slices.Contains(p.results, tohex(id)+" 3") })
		mainly(func() { p.f.disconnected() })
		time.Sleep(200 * time.Millisecond)
		left, _ := filepath.Glob(filepath.Join(inbox, ".relay-*"))
		check(t, "no unfinished files are left", len(left) == 0 && len(p.saved) == 3)
	})
}
