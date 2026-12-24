package main

import (
	"bufio"
	"encoding/hex"
	"flag"
	"fmt"
	"io"
	"os"
	"os/exec"
	"path/filepath"
	"runtime"
	"strconv"
	"strings"
	"testing"
	"time"
)

// These tests run this PC's real protocol code against the phone's real Java code (../tests/TestPeer.java), as ../tests/main.swift
// does for the Mac. They need a JDK: `java` and `javac` on the PATH or in JAVA_HOME.

var peerClasses string

func javaTool(name string) string {
	if home := os.Getenv("JAVA_HOME"); home != "" {
		return filepath.Join(home, "bin", name)
	}
	return name
}

func TestMain(m *testing.M) {
	flag.Parse()
	openAt = "127.0.0.1:0"
	queue := make(chan func(), 1<<16)
	onMain = func(f func()) { queue <- f }
	go func() {
		runtime.LockOSThread()
		for f := range queue {
			f()
		}
	}()
	if testing.Verbose() {
		note = func(format string, v ...any) { fmt.Printf("  "+format+"\n", v...) }
	}
	folder, err := os.MkdirTemp("", "relay-peer")
	if err != nil {
		panic(err)
	}
	peerClasses = folder
	args := []string{"-encoding", "UTF-8", "-d", folder}
	for _, n := range strings.Fields("Frames Crypto Link LoginCode Copied FileWire NearbySession NearbyWire GuestWire Mux About Trip Lengths") {
		args = append(args, filepath.Join("..", "android", "src", "dev", "clipbridge", n+".java"))
	}
	if out, err := exec.Command(javaTool("javac"), append(args, filepath.Join("..", "tests", "TestPeer.java"))...).CombinedOutput(); err != nil {
		fmt.Printf("the phone's code can't be compiled: %v\n%s", err, out)
		os.Exit(1)
	}
	code := m.Run()
	os.RemoveAll(folder)
	os.Exit(code)
}

// mainly runs f on the main thread and waits for it.
func mainly(f func()) {
	done := make(chan struct{})
	onMain(func() { f(); close(done) })
	<-done
}

// soon waits until something is true on the main thread.
func soon(most time.Duration, is func() bool) bool {
	for end := time.Now().Add(most); ; time.Sleep(10 * time.Millisecond) {
		ok := false
		mainly(func() { ok = is() })
		if ok || time.Now().After(end) {
			return ok
		}
	}
}

func check(t *testing.T, what string, ok bool) {
	t.Helper()
	if !ok {
		t.Errorf("FAIL %s", what)
	} else if testing.Verbose() {
		fmt.Println("PASS", what)
	}
}

func text(b []byte, err error) string { return string(b) }

// rig is a phone's code in a program of its own, with a link of this PC to it.
type rig struct {
	in  io.WriteCloser
	out *bufio.Reader

	link     *link
	queue    [][]byte
	recorded [][]byte
	tamper   func([]byte) []byte
	joined   joiner

	key                                  []byte
	pcCode, phoneCode, pcClip, phoneClip string
	gotCode                              string
	status                               []any
	statusCount, notReady, authFailed    int
	rang, delivered                      []string
	ended                                *bool
	pcPicture, phonePicture              []byte
	findable                             []bool
	gotPhoneName, gotPCName              string
	fileKind                             byte
	fileBody                             []byte
	phoneFileMessage                     string
	onFile                               func(kind byte, body []byte)
	onPhoneFile                          func(kind byte, body []byte)
}

func newRig(t *testing.T) *rig {
	c := exec.Command(javaTool("java"), "-Dfile.encoding=UTF-8", "-cp", peerClasses, "dev.clipbridge.TestPeer")
	in, _ := c.StdinPipe()
	out, _ := c.StdoutPipe()
	c.Stderr = os.Stderr
	if err := c.Start(); err != nil {
		t.Fatal(err)
	}
	r := &rig{in: in, out: bufio.NewReaderSize(out, 1<<20)}
	r.link = newLink(r)
	t.Cleanup(func() { in.Close(); c.Process.Kill(); c.Wait() })
	return r
}

func (r *rig) send(m []byte)          { r.queue = append(r.queue, split(m, 200)...) }
func (r *rig) applyClip(s string)     { r.pcClip = s }
func (r *rig) applyPicture(p []byte)  { r.pcPicture = p }
func (r *rig) applyCode(s string)     { r.gotCode = s }
func (r *rig) beFindable(on bool)     { r.findable = append(r.findable, on) }
func (r *rig) deviceName() string     { return "Sam’s Laptop" }
func (r *rig) phoneName(s string)     { r.gotPhoneName = s }
func (r *rig) pairingKey() []byte     { return r.key }
func (r *rig) setPairingKey(k []byte) { r.key = k }
func (r *rig) showCode(s string)      { r.pcCode = s }
func (r *rig) pairingEnded(ok bool)   { r.ended = &ok }
func (r *rig) phoneNotReady()         { r.notReady++ }
func (r *rig) authenticationFailed()  { r.authFailed++ }
func (r *rig) stateChanged()          {}
func (r *rig) pictureDelivered(n int, _ time.Duration) {
	r.delivered = append(r.delivered, fmt.Sprint("pc ", n))
}
func (r *rig) phoneStatus(battery int, charging, ringing bool) {
	r.status, r.statusCount = []any{battery, charging, ringing}, r.statusCount+1
}
func (r *rig) onFileMessage(kind byte, body []byte) {
	r.fileKind, r.fileBody = kind, body
	if r.onFile != nil {
		r.onFile(kind, body)
	}
}

func (r *rig) command(s string) []string {
	io.WriteString(r.in, s+"\n")
	var other []string
	for {
		line, err := r.out.ReadString('\n')
		if err != nil {
			return []string{"GONE"}
		}
		line = strings.TrimRight(line, "\r\n")
		if line == "DONE" {
			return other
		}
		word, rest, _ := strings.Cut(line, " ")
		switch word {
		case "P":
			if m := r.joined.add(unhex(rest)); m != nil {
				r.recorded = append(r.recorded, m)
				if r.tamper != nil {
					m = r.tamper(m)
				}
				r.link.onMessage(m)
			}
		case "CODE":
			r.phoneCode = rest
		case "NAME":
			r.gotPCName = string(unhex(rest))
		case "PIC":
			r.phonePicture = unhex(rest)
		case "DELIVERED":
			r.delivered = append(r.delivered, "phone "+rest)
		case "FILE":
			r.phoneFileMessage = rest
			if kind, body, _ := strings.Cut(rest, " "); r.onPhoneFile != nil {
				n, _ := strconv.Atoi(kind)
				r.onPhoneFile(byte(n), unhex(body))
			}
		case "RING":
			r.rang = append(r.rang, rest)
		case "CLIP":
			r.phoneClip = string(unhex(rest))
		default:
			other = append(other, line)
		}
	}
}

func unhex(s string) []byte {
	b, err := hex.DecodeString(s)
	if err != nil {
		panic(err)
	}
	return b
}

func tohex(b []byte) string { return hex.EncodeToString(b) }

func (r *rig) settle() {
	for len(r.queue) > 0 {
		p := r.queue[0]
		r.queue = r.queue[1:]
		r.command("P " + tohex(p))
	}
}

// more lets both sides send the rest of a picture, as Bluetooth does when it has room.
func (r *rig) more(times int) {
	for range times {
		r.link.sendMore()
		r.settle()
		r.command("MORE")
		r.settle()
	}
}

func (r *rig) phoneSends(p []byte)    { r.command("PICTURE " + tohex(p)); r.settle() }
func (r *rig) pcSends(p []byte)       { r.link.localPicture(p); r.settle() }
func (r *rig) phoneCopies(s string)   { r.command("COPY " + tohex([]byte(s))); r.settle() }
func (r *rig) phoneGetsCode(s string) { r.command("CODE " + s); r.settle() }
func (r *rig) pcCopies(s string)      { r.link.localCopy(s); r.settle() }
func (r *rig) connect()               { r.link.startSession(); r.settle() }
func (r *rig) disconnect() {
	r.queue, r.joined = nil, joiner{}
	r.link.disconnected()
	r.command("DISCONNECT")
}
func (r *rig) phoneSecure() bool { return r.command("SECURE")[0] == "SECURE true" }

func (r *rig) pair() {
	r.command("ALLOW 1")
	r.link.startPairing()
	r.settle()
	r.link.confirmPairing(true)
	r.settle()
	r.command("CONFIRM 1")
	r.connect()
}
