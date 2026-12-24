package main

import (
	"cmp"
	"errors"
	"fmt"
	"net"
	"os"
	"path/filepath"
	"slices"
	"strings"
	"time"
)

// foundPhone is a phone with Relay on the same network.
type foundPhone struct {
	// id is random; it stays the same under another name or address.
	id, name string
	// paired proves to this PC alone that it is the paired phone.
	paired string
	// addresses with the port
	addresses []string
}

// phoneFinder looks for phones while a window for sending is open.
type phoneFinder interface {
	start()
	stop()
	phones() []foundPhone
	// lookAgain asks those that were found for their address once more.
	lookAgain()
}

const ownDevice = "own"

// device is a phone that can be clicked.
type device struct {
	id, name, detail string
	enabled          bool
	// phone is nil for the paired one.
	phone *foundPhone
}

// sendJob is one window for sending: the files and the phones that can take them.
type sendJob struct {
	files   []string
	sizes   []uint64
	size    uint64
	devices []device
	// deliveries by device; the latest one for each.
	deliveries map[string]*delivery
	// shown is the device the text at the bottom is about.
	shown string
	// lookedLong: no phone was found for a while.
	lookedLong bool
	// onChange and close belong to the window.
	onChange func()
	close    func()
	// pointed tells whether the pointer is over the window.
	pointed func() bool
}

func (j *sendJob) name() string {
	if len(j.files) == 1 {
		return filepath.Base(j.files[0])
	}
	return fmt.Sprintf("%d files", len(j.files))
}

func (j *sendJob) hint() string {
	var others, any bool
	for _, d := range j.devices {
		others, any = others || d.phone != nil, any || d.enabled
	}
	switch {
	case others:
		return "Choose a phone. Other people’s phones ask first."
	case any:
		return "Click your phone to send"
	case j.lookedLong:
		return "Open Relay on a phone on the same Wi-Fi to find it here."
	}
	return "Looking for phones…"
}

// sender is behind every way to send files. Its windows show the phones that can take them, and a click on one sends them:
// the paired phone first, then others with Relay on the same network, whose users are asked. Closing a window does not stop
// files that are on their way. Used on the main thread.
type sender struct {
	settings *settings
	finder   phoneFinder
	// blocked: Windows’s firewall keeps phones from connecting to this PC. patience is how long to wait for one before saying so.
	blocked  func() bool
	patience time.Duration
	// ownPhone is the paired phone; its key is nil when there is none.
	ownPhone       func() (name string, key []byte, connected bool)
	sendToOwnPhone func(*delivery)
	pcName         func() string
	// tell the user about a problem that no window shows.
	tell func(string)
	// show opens a window.
	show func(*sendJob)
	// follow keeps the card up to date. False if it failed and no card says so.
	follow func(*delivery) bool

	open       []*sendJob
	deliveries []*delivery
}

// activity is for the menu.
func (s *sender) activity() []string {
	var all []string
	for _, d := range s.deliveries {
		if !d.state.isOver() {
			all = append(all, d.line())
		}
	}
	return all
}

func (s *sender) cancelAll() {
	for _, d := range slices.Clone(s.deliveries) {
		d.cancel()
	}
}

func (s *sender) send(paths []string) {
	j := &sendJob{deliveries: map[string]*delivery{}, onChange: func() {}, close: func() {}, pointed: func() bool { return false }}
	folder := ""
	for _, p := range paths {
		info, err := os.Stat(p)
		switch {
		case err != nil:
		case info.IsDir():
			folder = filepath.Base(p)
		case len(j.files) < 1000:
			j.files, j.sizes = append(j.files, p), append(j.sizes, uint64(info.Size()))
			j.size += uint64(info.Size())
		}
	}
	if folder != "" {
		s.tell("Relay can’t send folders. Compress “" + folder + "” first, then send the .zip file.")
	} else if len(j.files) == 0 && len(paths) > 0 {
		s.tell("Relay can’t open “" + filepath.Base(paths[0]) + "”.")
	}
	if len(j.files) == 0 {
		return
	}
	// One that has nothing on its way makes room for the new one.
	for _, o := range slices.Clone(s.open) {
		if o.idle() {
			o.close()
		}
	}
	s.open = append(s.open, j)
	s.finder.start()
	s.refresh()
	s.show(j)
	after(5*time.Second, func() {
		j.lookedLong = true
		j.onChange()
	})
	note("window for sending: %d files, %d KB", len(j.files), j.size>>10)
}

func (j *sendJob) idle() bool {
	for _, d := range j.deliveries {
		if !d.state.isOver() {
			return false
		}
	}
	return true
}

// closed: the user closed the window.
func (s *sender) closed(j *sendJob) {
	i := slices.Index(s.open, j)
	if i < 0 {
		return
	}
	s.open = slices.Delete(s.open, i, i+1)
	if len(s.open) == 0 {
		s.finder.stop()
	}
	// Nothing starts behind the user's back.
	for _, d := range j.deliveries {
		if d.state == connecting || d.state == comparing {
			d.cancel()
		}
	}
}

// refresh: the paired phone came or went, or another one did.
func (s *sender) refresh() {
	if len(s.open) == 0 {
		return
	}
	name, key, connected := s.ownPhone()
	var all []device
	own := ""
	if key != nil {
		own = tag("relay nearby paired phone", key)
		detail := "Not connected"
		if connected {
			detail = "Your phone"
		}
		all = append(all, device{id: ownDevice, name: capitalized(name), detail: detail, enabled: connected})
	}
	phones := s.finder.phones()
	slices.SortFunc(phones, func(a, b foundPhone) int {
		return cmp.Or(cmp.Compare(strings.ToLower(a.name), strings.ToLower(b.name)), cmp.Compare(a.id, b.id))
	})
	for _, p := range phones {
		if key != nil && p.paired == own {
			continue
		}
		detail := "Nearby"
		if s.settings.phone(receivers, p.id) != nil {
			detail = "Always accepts"
		}
		all = append(all, device{id: p.id, name: p.name, detail: detail, enabled: true, phone: &p})
	}
	for _, j := range s.open {
		j.list(all)
	}
}

// list: a phone stays while files go to it, also when it is locked and no longer shows itself.
func (j *sendJob) list(all []device) {
	now := slices.Clone(all)
	for _, old := range j.devices {
		d := j.deliveries[old.id]
		if d != nil && !d.state.isOver() && !slices.ContainsFunc(all, func(d device) bool { return d.id == old.id }) {
			now = append(now, old)
		}
	}
	j.devices = now
	if !slices.ContainsFunc(now, func(d device) bool { return d.id == j.shown }) {
		j.shown = ""
	}
	j.onChange()
}

// choose: the user clicked a phone. Those that have the files don't get them twice by accident.
func (s *sender) choose(j *sendJob, id string) {
	i := slices.IndexFunc(j.devices, func(d device) bool { return d.id == id })
	if i < 0 || !j.devices[i].enabled {
		return
	}
	if old := j.deliveries[id]; old != nil && (!old.state.isOver() || old.state == sent) {
		return
	}
	to := j.devices[i]
	d := newDelivery(j.files, j.sizes, to.name)
	d.onChange = func() { s.changed(d, j) }
	j.deliveries[id], j.shown = d, id
	s.deliveries = append(s.deliveries, d)
	if to.phone != nil {
		s.visit(*to.phone, d)
	} else {
		s.sendToOwnPhone(d)
	}
	j.onChange()
}

func (s *sender) unreachable(phone string) string {
	if s.blocked() {
		return phone + " can’t get through to this PC. Allow Relay in Windows Firewall: click its icon in the taskbar, then Allow Relay."
	}
	return phone + " can’t get through to this PC. Make sure both are on the same Wi-Fi."
}

// reach connects to a phone. If nobody answers, it may have another address by now. On another thread.
func (s *sender) reach(phone foundPhone) net.Conn {
	if c := connectTo(phone.addresses, 5*time.Second); c != nil {
		return c
	}
	onMain(s.finder.lookAgain)
	time.Sleep(1500 * time.Millisecond)
	now := make(chan []string, 1)
	onMain(func() {
		for _, p := range s.finder.phones() {
			if p.id == phone.id {
				now <- p.addresses
				return
			}
		}
		now <- nil
	})
	return connectTo(<-now, 5*time.Second)
}

func (s *sender) visit(phone foundPhone, d *delivery) {
	v := newPhoneVisit(d.files, d.sizes, s.settings.phone(receivers, phone.id), s.pcName(), func() net.Conn { return s.reach(phone) })
	started := time.Now()
	v.remember = func(key []byte) { s.settings.keepPhone(receivers, phone.id, key, phone.name) }
	v.onCode = func(code string) {
		d.code = code
		d.become(comparing, "")
	}
	stuck := false
	v.onStart = func() {
		d.become(moving, "")
		// The phone fetches the files, so nothing moves if it can’t get through to this PC.
		after(s.patience, func() {
			if d.state == moving && d.moved == 0 && d.size > 0 {
				stuck = true
				d.advise(s.unreachable(phone.name))
			}
		})
	}
	v.onProgress = func(moved uint64, lost bool) {
		if stuck && moved > 0 {
			stuck, d.hint = false, ""
		}
		d.progress(moved, lost)
	}
	v.onEnd = func(problem error) {
		note("files to another phone: sent %v, %d KB in %v", problem == nil, d.size>>10, time.Since(started).Round(time.Millisecond))
		if problem == nil {
			d.progress(d.size, false)
			d.become(sent, "")
			return
		}
		d.become(failed, visitProblem(problem, phone.name, d.moved > 0))
	}
	d.confirm = func() {
		if d.state != comparing {
			return
		}
		files := "The files have"
		if len(d.files) == 1 {
			files = "The file has"
		}
		d.become(waiting, "Waiting for "+phone.name+". "+files+" to be accepted there.")
		v.confirm()
	}
	d.cancel = func() {
		if !d.state.isOver() {
			d.become(cancelled, "")
			v.cancel()
		}
	}
	v.start()
}

func visitProblem(p error, phone string, began bool) string {
	switch {
	case errors.Is(p, errUnreachable):
		return "Couldn’t reach " + phone + ". Open Relay on it and try again."
	case errors.Is(p, errDeclined):
		return phone + " didn’t accept."
	case errors.Is(p, errFull):
		return "There isn’t enough space on " + phone + "."
	case errors.Is(p, errBusy):
		return phone + " is busy. Try again in a moment."
	case errors.Is(p, errLocked):
		return "Unlock " + phone + " and try again."
	case errors.Is(p, errNotConfirmed):
		return "The code wasn’t confirmed, so nothing was sent."
	case errors.Is(p, errCannotOpen):
		return "Relay couldn’t read one of the files."
	case errors.Is(p, errStopped):
		return phone + " stopped the transfer."
	case errors.Is(p, errNotSaved):
		return phone + " couldn’t save the file."
	case began:
		return "The connection to " + phone + " was lost. Try again."
	}
	return "Couldn’t send to " + phone + ". Try again."
}

func (s *sender) changed(d *delivery, j *sendJob) {
	j.onChange()
	told := s.follow(d)
	if !d.state.isOver() {
		return
	}
	s.deliveries = slices.DeleteFunc(slices.Clone(s.deliveries), func(o *delivery) bool { return o == d })
	open := slices.Contains(s.open, j)
	if d.state == failed && !open && !told {
		s.tell(d.words)
	}
	if d.state == sent && open {
		s.closeSoon(j)
	}
}

// closeSoon: once everything has arrived, unless the user may want to click another phone.
func (s *sender) closeSoon(j *sendJob) {
	after(2200*time.Millisecond, func() {
		if !slices.Contains(s.open, j) {
			return
		}
		more := false
		for _, d := range j.deliveries {
			if d.state != sent {
				return
			}
		}
		for _, d := range j.devices {
			more = more || d.enabled && j.deliveries[d.id] == nil
		}
		if more && j.pointed() {
			s.closeSoon(j)
			return
		}
		j.close()
	})
}
