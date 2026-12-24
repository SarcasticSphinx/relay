//go:build windows

package main

import (
	"bytes"
	"fmt"
	"image"
	"os"
	"os/exec"
	"path/filepath"
	"slices"
	"strings"
	"testing"
	"time"
	"unsafe"

	"golang.org/x/sys/windows"
)

// These tests are for the parts that talk to Windows. They leave the PC as it is: the clipboard is one of their own.

func TestClipboard(t *testing.T) {
	if os.Getenv("RELAY_CLIPBOARD") == "" {
		// Each “window station” has its own clipboard, so the user's stays as it is.
		c := exec.Command(os.Args[0], "-test.run=^TestClipboard$", "-test.v")
		c.Env = append(os.Environ(), "RELAY_CLIPBOARD=1")
		out, err := c.CombinedOutput()
		if err != nil {
			t.Fatalf("%v\n%s", err, out)
		}
		if testing.Verbose() {
			fmt.Printf("%s", out)
		}
		return
	}
	const all = 0x10000000
	station, _, err := user32.NewProc("CreateWindowStationW").Call(0, 0, all, 0)
	if station == 0 {
		t.Fatal(err)
	}
	if r, _, err := user32.NewProc("SetProcessWindowStation").Call(station); r == 0 {
		t.Fatal(err)
	}
	var c *clipboard
	var texts []string
	var pictures [][]byte
	want := true
	mainly(func() {
		desktop, _, err := user32.NewProc("CreateDesktopW").Call(uintptr(unsafe.Pointer(text16("relay"))), 0, 0, 0, all, 0)
		if r, _, _ := user32.NewProc("SetThreadDesktop").Call(desktop); r == 0 {
			t.Error(err)
		}
		const messagesOnly = ^uintptr(2)
		window, _, err := user32.NewProc("CreateWindowExW").Call(0, uintptr(unsafe.Pointer(text16("STATIC"))), 0, 0, 0, 0, 0, 0, messagesOnly, 0, 0, 0)
		if window == 0 {
			t.Error(err)
		}
		c = newClipboard(window)
		c.enable(true)
		c.onCopy = func(s string) { texts = append(texts, s) }
		c.onPicture = func(p []byte) { pictures = append(pictures, p) }
		c.pictures = func() bool { return want }
	})
	// copyAs is what another app does.
	copyAs := func(all ...clipData) {
		mainly(func() {
			c.put(all)
			c.seen = 0
			c.changed()
		})
	}
	utf := func(s string) []byte {
		u, _ := windows.UTF16FromString(s)
		return unsafe.Slice((*byte)(unsafe.Pointer(&u[0])), 2*len(u))
	}
	copyAs(clipData{formatText, utf("আমার 👨‍👩‍👧\r\nline")})
	check(t, "copied text is noticed", slices.Equal(texts, []string{"আমার 👨‍👩‍👧\nline"}))
	mainly(c.changed)
	check(t, "only once", len(texts) == 1)
	for _, f := range []uintptr{c.excluded, c.ignored, c.notKept, c.notUploaded} {
		copyAs(clipData{formatText, utf("password")}, clipData{f, make([]byte, 4)})
	}
	check(t, "what a password manager copies stays here", len(texts) == 1)
	copyAs(clipData{formatText, utf("shared")}, clipData{c.notKept, []byte{1, 0, 0, 0}})
	check(t, "but not what may be kept", len(texts) == 2)

	mainly(func() { c.write("one\ntwo\r\nthree", false); c.changed() })
	check(t, "text from the phone is no new copy", len(texts) == 2)
	mainly(func() { c.seen = 0; c.changed() })
	check(t, "and arrives as Windows apps expect it", texts[len(texts)-1] == "one\ntwo\nthree")
	mainly(func() { c.write("482913", true) })
	var kept, history bool
	mainly(func() {
		c.open(5, func() { kept, history = has(c.excluded), len(getData(c.notKept, 4)) == 4; closeClipboard.Call() }, func() {})
	})
	check(t, "a login code is marked as private", kept && history)

	p := gradient(300, 200)
	copyAs(clipData{formatDIB, toDIB(p)})
	check(t, "a copied picture is noticed", soon(5*time.Second, func() bool { return len(pictures) == 1 }))
	want = false
	copyAs(clipData{formatDIB, toDIB(gradient(50, 60))})
	want = true
	copyAs(clipData{formatDIB, toDIB(p)}, clipData{formatFiles, make([]byte, 20)})
	time.Sleep(300 * time.Millisecond)
	mainly(func() {})
	check(t, "not when that is off, nor a copied file", len(pictures) == 1)
	mainly(func() { c.writePicture(pictures[0]) })
	var size image.Point
	ok := soon(5*time.Second, func() bool {
		if !has(c.formatPNG) || !has(formatDIB) {
			return false
		}
		c.open(0, func() {
			if back, err := fromDIB(getData(formatDIB, 1<<30)); err == nil {
				size = back.Bounds().Size()
			}
			closeClipboard.Call()
		}, func() {})
		return true
	})
	check(t, "a picture from the phone can be pasted", ok && size == p.Rect.Size())
	mainly(func() { c.enable(false) })
	copyAs(clipData{formatText, utf("while off")})
	check(t, "nothing is read while no phone is paired", len(texts) == 3)
}

func TestFilesInWindows(t *testing.T) {
	d := t.TempDir()
	a, b := filepath.Join(d, "a.txt"), filepath.Join(d, "b.txt")
	os.WriteFile(a, []byte("a"), 0o600)
	os.WriteFile(b, []byte("b"), 0o600)
	check(t, "a file is never replaced", moveNew(a, b) != nil && moveNew(a, filepath.Join(d, "c.txt")) == nil)
	markForeign(b)
	mark, _ := os.ReadFile(b + ":Zone.Identifier")
	check(t, "files are marked as coming from elsewhere", bytes.Contains(mark, []byte("ZoneId=3")))
	setHidden(b, true)
	h, _ := windows.GetFileAttributes(text16(b))
	setHidden(b, false)
	v, _ := windows.GetFileAttributes(text16(b))
	check(t, "files can be hidden", h&windows.FILE_ATTRIBUTE_HIDDEN != 0 && v&windows.FILE_ATTRIBUTE_HIDDEN == 0)
	free, err := freeSpace(d)
	check(t, "there is a number for the free space", err == nil && free > 0)
	note("addresses %v, name %s, Bluetooth %v", localAddresses(), computerName(), radioOn())
	stop := keepAwake()
	stop()
}

// The network is this PC's own: what it announces it also has to find.
func TestDiscovery(t *testing.T) {
	if len(localAddresses()) == 0 {
		t.Skip("this PC is in no network")
	}
	id := tohex(random(8))
	name := "Relay test, " + id[:4] + " ’১ Ä"
	var a *announcement
	f := newFinder()
	f.kind = computerType
	mainly(func() { a = announce(name, 4242, [][2]string{{"id", id}, {"p", "00ff"}}); f.start() })
	defer mainly(func() { f.stop() })
	mine := func() *foundPhone {
		for _, p := range f.phones() {
			if p.id == id {
				return &p
			}
		}
		return nil
	}
	ok := soon(12*time.Second, func() bool { return mine() != nil })
	check(t, "this PC finds what it announces", ok)
	if !ok {
		mainly(func() { a.end() })
		return
	}
	var p foundPhone
	mainly(func() { p = *mine() })
	check(t, fmt.Sprintf("with its name, address and what it says %+v", p), p.paired == "00ff" && strings.HasSuffix(p.addresses[0], ":4242") &&
		// Windows writes only its own names in small letters.
		strings.EqualFold(p.name, name))
	mainly(func() { a.end() })
	check(t, "and notices that it is gone", soon(30*time.Second, func() bool { return mine() == nil }))
}

func TestWifi(t *testing.T) {
	w, err := openWifi()
	if err != nil {
		t.Skip(err)
	}
	defer w.close()
	note("Wi-Fi radios %+v, in a saved network: %v", w.radios(), w.current() != "")
	check(t, "Wi-Fi can be asked", len(w.radios()) > 0)
	n := newPhoneNetwork()
	refused := false
	n.join("Somebody's network", "password1", func(ok bool) { refused = !ok })
	check(t, "only a phone's own network is joined", refused && !n.joined())
	check(t, "a name can't break the profile", strings.Contains(networkProfile("DIRECT-<&>", "a\"<b>&'cdef"), "&lt;b&gt;&amp;"))
}
