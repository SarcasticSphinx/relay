package main

import (
	"bufio"
	"encoding/hex"
	"io"
	"os"
	"os/exec"
	"strings"
	"testing"
	"time"
)

// Talks to the phone's real code (../android), which TestPeer runs as a program of its own.
type phone struct {
	t      *testing.T
	in     io.Writer
	out    *bufio.Scanner
	link   *link
	joined joiner
	queue  [][]byte

	phoneCode, code, name, got, clip string
	ended                            []bool
	unready, secures, delivers, size int
	errors                           []error
}

func (p *phone) send(m []byte)                  { p.queue = append(p.queue, m) }
func (p *phone) showCode(c string)              { p.code = c }
func (p *phone) pairingEnded(ok bool)           { p.ended = append(p.ended, ok) }
func (p *phone) notReady()                      { p.unready++ }
func (p *phone) secured()                       { p.secures++ }
func (p *phone) phoneName(n string)             { p.name = n }
func (p *phone) text(s string)                  { p.got = s }
func (p *phone) delivered(time.Duration)        { p.delivers++ }
func (p *phone) picture(n int, _ time.Duration) { p.size = n }
func (p *phone) broken(err error)               { p.errors = append(p.errors, err) }

func start(t *testing.T) *phone {
	c := exec.Command("java", "-cp", os.Getenv("PEER"), "dev.clipbridge.TestPeer")
	c.Stderr = os.Stderr
	in, _ := c.StdinPipe()
	out, _ := c.StdoutPipe()
	if err := c.Start(); err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { c.Process.Kill(); c.Wait() })
	p := &phone{t: t, in: in, out: bufio.NewScanner(out)}
	p.out.Buffer(nil, 32<<20)
	p.link = &link{host: p, name: "Test PC"}
	return p
}

// do gives the phone a command, and passes everything on until both sides are quiet.
func (p *phone) do(command string) {
	p.t.Helper()
	if command != "" {
		p.command(command)
	}
	for len(p.queue) > 0 {
		m := p.queue[0]
		p.queue = p.queue[1:]
		for _, packet := range split(m, 180) {
			p.command("P " + hex.EncodeToString(packet))
		}
	}
}

func (p *phone) command(s string) {
	io.WriteString(p.in, s+"\n")
	for p.out.Scan() {
		word, rest, _ := strings.Cut(p.out.Text(), " ")
		switch word {
		case "DONE":
			return
		case "P":
			b, _ := hex.DecodeString(rest)
			if m := p.joined.add(b); m != nil {
				p.link.message(m)
			}
		case "CODE":
			p.phoneCode = rest
		case "CLIP":
			b, _ := hex.DecodeString(rest)
			p.clip = string(b)
		}
	}
	p.t.Fatal("the phone's program ended")
}

func (p *phone) pair() {
	p.t.Helper()
	p.link.begin()
	p.do("")
	if len(p.code) != 6 || p.code != p.phoneCode {
		p.t.Fatalf("codes: %q here, %q on the phone", p.code, p.phoneCode)
	}
	p.do("CONFIRM 1")
	p.link.confirm(true)
	p.do("")
	if !p.link.secure || len(p.ended) != 1 || !p.ended[0] || p.name != "Sam's Pixel" {
		p.t.Fatalf("not paired: %+v", p)
	}
}

func text(s string) string { return "COPY " + hex.EncodeToString([]byte(s)) }

func TestTexts(t *testing.T) {
	p := start(t)
	p.pair()
	for _, s := range []string{"Hello", "বাংলা, emoji 🚀 and\r\nlines", strings.Repeat("long ", 60_000)} {
		p.do(text(s))
		if p.got != s {
			t.Fatalf("phone to PC: %d of %d bytes", len(p.got), len(s))
		}
		back := s + " back"
		before := p.delivers
		if !p.link.copied(back) {
			t.Fatal("not sent")
		}
		p.do("")
		if p.clip != back || p.delivers != before+1 {
			t.Fatalf("PC to phone: %d of %d bytes, confirmed %d", len(p.clip), len(back), p.delivers-before)
		}
	}
	if len(p.errors) > 0 {
		t.Fatal(p.errors)
	}
}

func TestSpeedTest(t *testing.T) {
	p := start(t)
	p.pair()
	p.do("SHARE " + hex.EncodeToString(random(1<<20)))
	for i := 0; i < 80 && p.size == 0; i++ {
		p.do("MORE")
	}
	if p.size != 1<<20 {
		t.Fatal("arrived:", p.size)
	}
}

func TestReconnects(t *testing.T) {
	p := start(t)
	p.pair()
	for i := range 3 {
		p.link.disconnected()
		p.joined = joiner{}
		p.do("DISCONNECT")
		p.do(text("while apart " + string(rune('a'+i))))
		p.link.begin()
		p.do("")
		if !p.link.secure || p.got != "while apart "+string(rune('a'+i)) {
			t.Fatalf("round %d: secure %v, got %q", i, p.link.secure, p.got)
		}
	}
	if p.secures != 4 {
		t.Fatal(p.secures)
	}
}

func TestSlowYesOnThePhone(t *testing.T) {
	p := start(t)
	p.link.begin()
	p.do("")
	p.link.confirm(true) // before the phone's user
	p.do("")
	if p.link.secure || p.unready != 1 {
		t.Fatal("the phone should not be ready", p.unready)
	}
	p.do("CONFIRM 1")
	p.link.begin()
	p.do("")
	if !p.link.secure {
		t.Fatal("not connected")
	}
}

func TestNo(t *testing.T) {
	p := start(t)
	p.do("ALLOW 0")
	p.link.begin()
	p.do("")
	if p.unready != 1 || p.code != "" {
		t.Fatal("paired without permission")
	}
	p.do("ALLOW 1")
	p.link.begin()
	p.do("")
	p.do("CONFIRM 0") // no on the phone
	if len(p.ended) != 1 || p.ended[0] || p.link.key != nil {
		t.Fatal("the phone's no was not heard")
	}
	p.link.begin()
	p.do("")
	p.link.confirm(false) // no here
	p.do("")
	if len(p.ended) != 2 || p.ended[1] || p.link.key != nil {
		t.Fatal("no here")
	}
}

func TestWrongKey(t *testing.T) {
	p := start(t)
	p.pair()
	p.do("BADKEY")
	p.link.begin()
	p.do("")
	if p.link.secure || len(p.errors) == 0 {
		t.Fatal("a wrong key was accepted")
	}
}
