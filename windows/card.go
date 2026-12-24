package main

import (
	"fmt"
	"path/filepath"
	"strconv"
)

type cardPhase int

const (
	cardMoving cardPhase = iota
	cardArrived
	cardProblem
	// cardGone: the user cancelled the files, so it leaves without a word.
	cardGone
)

// card is the pop-up for files on their way, like the one of the Android app and the Mac's. Putting it away doesn't stop the
// files; it comes back once they are there.
type card struct {
	id int
	// key stands for the files.
	key         any
	phase       cardPhase
	name        string
	size, moved uint64
	lost, aside bool
	files       []string
	// to is the phone that gets the files; empty for files that arrive.
	to string
}

func (a *app) newCard(key any, phase cardPhase, name string, size uint64) *card {
	a.cards++
	a.card = &card{id: a.cards, key: key, phase: phase, name: name, size: size}
	return a.card
}

// cardOf is the card for these files while they are on their way.
func (a *app) cardOf(key any) *card {
	if c := a.card; c != nil && c.key == key && c.phase == cardMoving {
		return c
	}
	return nil
}

func (a *app) startCard(key any, name string, size uint64) {
	a.newCard(key, cardMoving, name, size)
	a.screens.showCard()
}

func (a *app) moveCard(key any, name string, moved uint64, lost bool) {
	if c := a.cardOf(key); c != nil {
		c.name, c.moved, c.lost = name, moved, lost
	}
}

func (a *app) finishCard(key any, size uint64, files []string) {
	c := a.cardOf(key)
	if c == nil || c.aside {
		c = a.newCard(key, cardArrived, "", size)
	}
	c.phase, c.moved, c.lost, c.files, c.name = cardArrived, size, false, files, filepath.Base(files[0])
	if len(files) > 1 {
		c.name = fmt.Sprintf("%d files", len(files))
	}
	a.screens.showCard()
}

// failCard says what went wrong, but not about files that were cancelled.
func (a *app) failCard(key any, problem string) {
	if a.cardOf(key) != nil {
		a.newCard(key, cardProblem, problem, 0)
		a.screens.showCard()
	}
}

func (a *app) dropCard(key any) {
	if c := a.cardOf(key); c != nil {
		c.phase = cardGone
		a.screens.showCard()
	}
}

// cardLeft: the card is no longer on the screen.
func (a *app) cardLeft() {
	if c := a.card; c != nil && c.phase == cardMoving {
		c.aside = true
	} else {
		a.card = nil
	}
}

// followFile keeps the card up to date with what the paired phone sends.
func (a *app) followFile() {
	i := a.files.incoming
	if i == nil {
		return
	}
	if i != a.coming {
		a.coming = i
		a.startCard(i, i.name, i.size)
	}
	a.moveCard(i, i.name, i.moved, i.lost)
}

func (a *app) fileFailed(i *incoming, result byte) {
	switch result {
	case fileCancelled:
		a.dropCard(i)
	case fileFull:
		a.failCard(i, "There isn’t enough space on this PC for “"+i.name+"”.")
	default:
		if i.problem != "" {
			a.failCard(i, i.problem)
			return
		}
		a.failCard(i, "Couldn’t receive “"+i.name+"”. Try again.")
	}
}

// followKnown shows files from another phone that is always accepted.
func (a *app) followKnown(r *request) {
	name := func() string {
		for _, x := range a.arriving {
			if x.request == r && r.count == 1 && x.name != "" {
				return x.name
			}
		}
		if r.count == 1 {
			return "A file from " + r.phone
		}
		return fmt.Sprintf("%d files from %s", r.count, r.phone)
	}
	a.startCard(r, name(), r.size)
	a.follow(r, func() { a.moveCard(r, name(), a.movedOf(r), false) }, func(files []string, complete bool) {
		note("files from a known phone: %d, all: %v", len(files), complete)
		switch {
		case complete && len(files) > 0:
			a.finishCard(r, r.size, files)
		case len(files) > 0:
			a.failCard(r, fmt.Sprintf("The transfer from %s stopped. %d of %d files are in your Downloads.", r.phone, len(files), r.count))
		default:
			a.failCard(r, "The transfer from "+r.phone+" stopped.")
		}
	})
}

// followDelivery does the same for files that go to a phone. False if it failed and no card says so.
func (a *app) followDelivery(d *delivery) bool {
	switch d.state {
	case moving:
		if !d.carded {
			d.carded = true
			a.newCard(d, cardMoving, d.what(), d.size).to = d.phone
			a.screens.showCard()
		}
		a.moveCard(d, d.what(), d.moved, d.lost)
	case sent:
		c := a.cardOf(d)
		if c == nil && a.card != nil && a.card.phase == cardMoving && !a.card.aside {
			return true // other files are on their way there
		}
		if c == nil || c.aside {
			c = a.newCard(d, cardArrived, d.what(), d.size)
			c.to = d.phone
		}
		c.phase, c.moved, c.lost = cardArrived, d.size, false
		a.screens.showCard()
	case cancelled:
		a.dropCard(d)
	case failed:
		told := a.cardOf(d) != nil
		a.failCard(d, d.words)
		return told
	}
	return true
}

type cardView struct {
	ID    string `json:"id"`
	Phase string `json:"phase"`
	Name  string `json:"name"`
	Size  uint64 `json:"size"`
	Moved uint64 `json:"moved"`
	Lost  bool   `json:"lost"`
	Files int    `json:"files"`
	To    string `json:"to"`
}

func (a *app) cardView() cardView {
	c := a.card
	if c == nil {
		return cardView{Phase: "gone"}
	}
	return cardView{ID: strconv.Itoa(c.id), Phase: [...]string{"moving", "arrived", "problem", "gone"}[c.phase], Name: c.name, Size: c.size, Moved: c.moved, Lost: c.lost, Files: len(c.files), To: c.to}
}
