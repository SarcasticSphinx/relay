package main

import (
	"fmt"
	"path/filepath"
)

type deliveryState int

const (
	connecting deliveryState = iota
	comparing                // a new phone: both screens show the code
	waiting                  // something has to happen on the phone first; words says what
	moving
	sent
	cancelled
	failed // words says why
)

func (s deliveryState) isOver() bool { return s >= sent }

// delivery is files on their way to one phone, for the window and the menu. Used on the main thread.
type delivery struct {
	files []string
	sizes []uint64
	size  uint64
	phone string

	state       deliveryState
	code, words string
	moved       uint64
	// done is the files that are already there, in bytes.
	done uint64
	// lost: the connection is gone, and the phone is looking for this PC again.
	lost bool
	// carded: it has had a card.
	carded bool
	// hint is what would make it faster.
	hint     string
	onChange func()
	// confirm: the user says that the phone shows the same code.
	confirm, cancel func()
}

func newDelivery(files []string, sizes []uint64, phone string) *delivery {
	d := &delivery{files: files, sizes: sizes, phone: phone, onChange: func() {}, confirm: func() {}, cancel: func() {}}
	for _, n := range sizes {
		d.size += n
	}
	return d
}

// become: once it is over, nothing that was still on its way changes that.
func (d *delivery) become(s deliveryState, words string) {
	if d.state.isOver() || d.state == s && d.words == words {
		return
	}
	d.state, d.words = s, words
	d.onChange()
}

func (d *delivery) progress(bytes uint64, lost bool) {
	if d.state.isOver() {
		return
	}
	d.moved, d.lost = min(bytes, d.size), lost
	if bytes > 0 {
		d.state, d.words = moving, ""
	}
	d.onChange()
}

func (d *delivery) advise(hint string) {
	d.hint = hint
	d.onChange()
}

func (d *delivery) percent() int {
	if d.size == 0 {
		if d.state == sent {
			return 100
		}
		return 0
	}
	return int(d.moved * 100 / d.size)
}

func (d *delivery) what() string {
	if len(d.files) == 1 {
		return filepath.Base(d.files[0])
	}
	return fmt.Sprintf("%d files", len(d.files))
}

// line is for the menu, for example “Sending film.mp4 to Pixel 8a: 40%”.
func (d *delivery) line() string {
	if d.state == waiting {
		return d.words
	}
	s := "Sending " + d.what() + " to " + d.phone
	if d.state == moving {
		s += fmt.Sprintf(": %d%%", d.percent())
		if d.lost {
			s += ", reconnecting"
		}
	}
	return s
}
