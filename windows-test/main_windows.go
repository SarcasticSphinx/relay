// Tries Relay's connection between a phone and a Windows PC. It needs the app “Relay Test” on the phone.
package main

import (
	"bufio"
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"runtime"
	"strings"
	"sync"
	"time"

	"golang.org/x/sys/windows"
	"tinygo.org/x/bluetooth"
)

// Relay's numbers with 01 in the middle, so that the real Relay is left alone.
var (
	service = uuid("7b1e0101-5c0a-4b7e-9d43-c11bb21d6e01")
	rx      = uuid("7b1e0102-5c0a-4b7e-9d43-c11bb21d6e01")
	tx      = uuid("7b1e0103-5c0a-4b7e-9d43-c11bb21d6e01")
)

func uuid(s string) bluetooth.UUID {
	u, err := bluetooth.ParseUUID(s)
	if err != nil {
		panic(err)
	}
	return u
}

// app is touched by its own loop only. Everything else sends it something to do.
type app struct {
	link   link
	do     chan func()
	log    *os.File
	line   *line // the connection, if there is one
	asking bool  // for the code
}

// line is one Bluetooth connection.
type line struct {
	device  bluetooth.Device
	rx      bluetooth.DeviceCharacteristic
	packets chan []byte
	written chan struct{}
	lost    chan struct{}
	once    sync.Once
}

func (l *line) drop() { l.once.Do(func() { close(l.lost) }) }

func (a *app) say(format string, v ...any) {
	fmt.Printf("  "+format+"\n", v...)
	a.note(format, v...)
}

// note goes to the log only. Copied texts never do.
func (a *app) note(format string, v ...any) {
	if a.log != nil {
		fmt.Fprintf(a.log, time.Now().Format("15:04:05.000 ")+format+"\r\n", v...)
	}
}

func init() { runtime.LockOSThread() } // Windows's Bluetooth lives as long as the thread that started it

func main() {
	a := &app{do: make(chan func(), 1<<14)}
	if exe, err := os.Executable(); err == nil {
		a.log, _ = os.Create(filepath.Join(filepath.Dir(exe), "relay-test-log.txt"))
	}
	name, _ := os.Hostname()
	if name == "" {
		name = "Windows PC"
	}
	a.link = link{host: a, name: name}
	v := windows.RtlGetVersion()
	fmt.Print("\n  RELAY TEST\n\n")
	a.note("Windows %d.%d build %d, %s", v.MajorVersion, v.MinorVersion, v.BuildNumber, runtime.GOARCH)

	if err := bluetooth.DefaultAdapter.Enable(); err != nil {
		a.say("Windows did not start Bluetooth: %v", err)
		a.leave()
	}
	bluetooth.DefaultAdapter.SetConnectionStateHandler(func(_ bluetooth.Device, s bluetooth.ConnectionState) {
		if !s.Connected {
			a.do <- func() {
				if a.line != nil {
					a.line.drop()
				}
			}
		}
	})
	go a.connections()
	go func() {
		in := bufio.NewScanner(os.Stdin)
		for in.Scan() {
			s := strings.ToLower(strings.TrimSpace(in.Text()))
			a.do <- func() { a.typed(s) }
		}
	}()
	for f := range a.do {
		f()
	}
}

func (a *app) leave() {
	fmt.Print("\n  Press Enter to close.")
	bufio.NewReader(os.Stdin).ReadString('\n')
	os.Exit(1)
}

// ask runs f in the loop and waits for it.
func (a *app) ask(f func()) {
	done := make(chan struct{})
	a.do <- func() { f(); close(done) }
	<-done
}

// connections finds the phone and stays connected, over and over.
func (a *app) connections() {
	for {
		l, err := a.connect()
		if err != nil {
			a.ask(func() { a.say("Not connected: %v. Trying again.", err) })
			time.Sleep(3 * time.Second)
			continue
		}
		<-l.lost
		a.ask(func() {
			a.line = nil
			close(l.packets)
			a.asking = false
			a.link.disconnected()
			a.say("The connection has ended. Looking for the phone again.")
		})
		// Windows's objects may go only when nobody writes any more.
		select {
		case <-l.written:
			l.device.Disconnect()
		case <-time.After(10 * time.Second):
			a.ask(func() { a.note("a write never returned") })
		}
		time.Sleep(time.Second)
	}
}

func (a *app) find() (bluetooth.Address, error) {
	var found *bluetooth.Address
	var once sync.Once
	help := time.AfterFunc(20*time.Second, func() {
		a.do <- func() {
			a.say("Still looking. Is Relay Test open on the phone, and is Bluetooth on, on both?")
		}
	})
	defer help.Stop()
	others := map[bluetooth.Address]bool{}
	began := time.Now()
	err := bluetooth.DefaultAdapter.Scan(func(ad *bluetooth.Adapter, r bluetooth.ScanResult) {
		others[r.Address] = true
		if r.HasServiceUUID(service) {
			once.Do(func() {
				found = &r.Address
				rssi, seen, took := r.RSSI, len(others), time.Since(began)
				a.do <- func() {
					a.note("found after %v, signal %d dBm, %d devices seen", took.Round(time.Millisecond), rssi, seen)
				}
				ad.StopScan()
			})
		}
	})
	if found != nil {
		return *found, nil
	}
	if err == nil {
		err = errors.New("the search ended")
	}
	return bluetooth.Address{}, fmt.Errorf("cannot search, is Bluetooth on? (%w)", err)
}

func (a *app) connect() (*line, error) {
	a.ask(func() { a.say("Looking for your phone. Open Relay Test on it.") })
	at, err := a.find()
	if err != nil {
		return nil, err
	}
	began := time.Now()
	d, err := bluetooth.DefaultAdapter.Connect(at, bluetooth.ConnectionParams{})
	if err != nil {
		return nil, err
	}
	l := &line{device: d, packets: make(chan []byte, 1<<13), written: make(chan struct{}), lost: make(chan struct{})}
	step := func(what string, err error) (*line, error) {
		d.Disconnect()
		return nil, fmt.Errorf("%s: %w", what, err)
	}
	s, err := d.DiscoverServices([]bluetooth.UUID{service})
	if err != nil {
		return step("finding Relay on the phone", err)
	}
	c, err := s[0].DiscoverCharacteristics([]bluetooth.UUID{rx, tx})
	if err != nil {
		return step("finding Relay's channels", err)
	}
	l.rx = c[0]
	var in joiner
	a.ask(func() { a.line = l })
	err = c[1].EnableNotifications(func(p []byte) {
		p = append([]byte(nil), p...)
		a.do <- func() {
			if a.line != l {
				return
			}
			if m := in.add(p); m != nil {
				a.link.message(m)
			}
		}
	})
	if err != nil {
		a.ask(func() { a.line = nil })
		return step("listening to the phone", err)
	}
	go l.write(a)
	a.ask(func() {
		size, err := l.rx.GetMTU()
		a.note("connected after %v, packet size %d %v", time.Since(began).Round(time.Millisecond), size, err)
		a.link.begin()
	})
	return l, nil
}

// write sends packets in order. The phone confirms only the last one of a message, which is much faster.
func (l *line) write(a *app) {
	defer close(l.written)
	for p := range l.packets {
		var err error
		if p[0]&2 != 0 {
			_, err = l.rx.Write(p)
		} else {
			_, err = l.rx.WriteWithoutResponse(p)
		}
		if err != nil {
			a.do <- func() { a.note("writing failed: %v", err); l.drop() }
			for range l.packets {
			}
			return
		}
	}
}

func (a *app) typed(s string) {
	switch {
	case a.asking:
		if s != "y" && s != "yes" && s != "n" && s != "no" {
			fmt.Print("  Type y or n, then Enter: ")
			return
		}
		a.asking = false
		a.note("the code was answered here")
		a.link.confirm(s[0] == 'y')
		if s[0] == 'y' && !a.link.secure {
			a.say("Now tap “Same code” on the phone, too.")
		}
	case !a.link.secure:
		a.say("Not connected yet.")
	default:
		text, err := clipboard()
		if err != nil {
			a.say("Could not read the clipboard: %v", err)
		} else if !a.link.copied(text) {
			a.say("Copy some text on the PC first, then press Enter.")
		} else {
			a.note("sent %d bytes", len(text))
		}
	}
}

// later tries again to pair or talk, if this is still the same connection.
func (a *app) later(after time.Duration) {
	l := a.line
	time.AfterFunc(after, func() {
		a.do <- func() {
			if l != nil && a.line == l && !a.link.secure && !a.asking {
				a.link.begin()
			}
		}
	})
}

// From the protocol

func (a *app) send(m []byte) {
	if a.line == nil {
		return
	}
	size := 23
	if n, err := a.line.rx.GetMTU(); err == nil && n > 23 {
		size = int(n)
	}
	for _, p := range split(m, min(size-3, 500)) {
		select {
		case a.line.packets <- p:
		default:
			a.note("too much to send at once")
			a.line.drop()
			return
		}
	}
}

func (a *app) showCode(c string) {
	a.asking = true
	fmt.Printf("\n      %s %s\n\n", c[:3], c[3:])
	a.note("a code is shown")
	fmt.Print("  Does the phone show the same code? Type y or n, then Enter: ")
}

func (a *app) pairingEnded(ok bool) {
	a.asking = false
	if ok {
		a.note("paired")
		return
	}
	a.say("Not paired. Trying again.")
	a.later(3 * time.Second)
}

func (a *app) notReady() { a.later(2 * time.Second) }

func (a *app) secured() {
	a.say("")
	a.say("CONNECTED, and encrypted.")
	fmt.Print("\n  1. Copy text on the phone, open Relay Test, tap “Send what I copied”. Then paste it here.\n" +
		"  2. Copy text on this PC and press Enter here. Then paste it on the phone.\n" +
		"  3. Tap “Speed test” on the phone.\n\n")
}

func (a *app) phoneName(n string) { a.say("Phone: %s", n) }

func (a *app) text(s string) {
	if err := setClipboard(s); err != nil {
		a.say("Text arrived, but Windows did not take it onto the clipboard: %v", err)
		return
	}
	a.say("Text from the phone, %d characters. Paste it with Ctrl+V.", len([]rune(s)))
}

func (a *app) delivered(took time.Duration) {
	a.say("The phone has your text (%d ms).", took.Milliseconds())
}

func (a *app) picture(n int, took time.Duration) {
	a.say("Speed test: %d KB in %.1f seconds, %.0f KB/s.", n>>10, took.Seconds(), float64(n)/1000/took.Seconds())
}

func (a *app) broken(err error) {
	a.say("Relay's protocol failed: %v", err)
	a.link.key = nil
	if a.line != nil {
		a.line.drop()
	}
}
