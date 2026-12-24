package main

import (
	"net"
	"sync/atomic"
	"time"
)

// wire is a connection that is lost when nothing moves for a while, however long the whole takes.
type wire struct {
	net.Conn
	reading, writing atomic.Int64 // how long one step may take; 0 is forever
}

func newWire(c net.Conn, most time.Duration) *wire {
	w := &wire{Conn: c}
	w.limit(most)
	return w
}

func (w *wire) limit(most time.Duration) {
	w.limitReading(most)
	w.writing.Store(int64(most))
}

// limitReading also counts for someone who is reading already.
func (w *wire) limitReading(most time.Duration) {
	w.reading.Store(int64(most))
	w.SetReadDeadline(until(most))
}

func until(most time.Duration) time.Time {
	if most == 0 {
		return time.Time{}
	}
	return time.Now().Add(most)
}

// fill reads until b is full.
func (w *wire) fill(b []byte) error {
	for len(b) > 0 {
		if most := time.Duration(w.reading.Load()); most > 0 {
			w.SetReadDeadline(time.Now().Add(most))
		}
		n, err := w.Conn.Read(b)
		b = b[n:]
		if err != nil && len(b) > 0 {
			return errLost
		}
	}
	return nil
}

func (w *wire) take(n int) ([]byte, error) {
	b := make([]byte, n)
	return b, w.fill(b)
}

// put writes everything. In pieces, because the time counts for each of them.
func (w *wire) put(b []byte) error {
	for len(b) > 0 {
		w.SetWriteDeadline(until(time.Duration(w.writing.Load())))
		n, err := w.Conn.Write(b[:min(len(b), 32<<10)])
		b = b[n:]
		if err != nil {
			return errLost
		}
	}
	return nil
}

// door is a port of this PC where phones connect. It can be used for several files, one after the other.
type door struct {
	port     uint16
	listener net.Listener
	conns    chan net.Conn
	closed   chan struct{}
	// next came too late for one file, and is for the one after it.
	next net.Conn
}

// openAt is every address of this PC. Tests need only the one that others can't reach, for which the firewall doesn't ask.
var openAt = ":0"

func openDoor() (*door, error) {
	l, err := net.Listen("tcp", openAt)
	if err != nil {
		return nil, err
	}
	d := &door{port: uint16(l.Addr().(*net.TCPAddr).Port), listener: l, conns: make(chan net.Conn), closed: make(chan struct{})}
	go func() {
		for {
			c, err := l.Accept()
			if err != nil {
				select {
				case <-d.closed:
					return
				case <-time.After(100 * time.Millisecond):
					continue
				}
			}
			if !isNear(c.RemoteAddr()) {
				c.Close()
				continue
			}
			select {
			case d.conns <- c:
			case <-d.closed:
				c.Close()
				return
			}
		}
	}()
	return d, nil
}

func (d *door) close() {
	close(d.closed)
	d.listener.Close()
	if d.next != nil {
		d.next.Close()
	}
}

// isNear is false for an IPv6 address from outside this PC's own network, which has no business here.
func isNear(a net.Addr) bool {
	t, ok := a.(*net.TCPAddr)
	return ok && (t.IP.To4() != nil || t.IP.IsLinkLocalUnicast())
}

// connectTo connects to the first of these addresses that answers.
func connectTo(addresses []string, most time.Duration) net.Conn {
	for _, a := range addresses {
		if c, err := net.DialTimeout("tcp", a, most); err == nil {
			return c
		}
	}
	return nil
}
