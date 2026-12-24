package main

import (
	"encoding/hex"
	"fmt"
	"os"
	"path/filepath"
	"regexp"
	"slices"
	"time"
)

// radio is the Bluetooth connection to the phone.
type radio interface {
	send(message []byte)
	isReady() bool
	// trouble is why there can't be a connection, for example “Bluetooth is off”.
	trouble() string
	// taken: another computer has just connected to the phone, which listens only to the last one.
	taken() bool
}

// clips is this PC's clipboard.
type clips interface {
	write(text string, secret bool)
	writePicture(picture []byte)
	enable(on bool)
}

// screens is everything the user sees.
type screens interface {
	// refresh: something that a window, the icon or the menu shows is different now.
	refresh()
	showPairing()
	showRequest()
	showSending(*sendJob)
	// alert tells the user about a problem.
	alert(problem string)
	// showCard: there is another card for files on their way, or something else happened to it.
	showCard()
}

type pairingPhase int

const (
	notPairing pairingPhase = iota
	lookingForPhone
	comparingCodes
	confirmingOnPhone
	paired
)

// app connects everything. Used on the main thread.
type app struct {
	settings *settings
	link     *link
	files    *fileSharing
	server   *nearbyServer
	sender   *sender

	radio    radio
	clips    clips
	screens  screens
	findable func(on bool)
	// announce shows this PC to phones on the same network; port 0 ends that.
	announce func(port uint16, about [][2]string)
	// keepOpening makes Relay open when the user signs in to Windows.
	keepOpening func()

	// The pairing window, and the code in it
	pairing pairingPhase
	code    string
	attempt *time.Ticker
	// needsPairing: the phone doesn't know this PC any more.
	needsPairing bool
	// confirmed is when the user said here that the codes match.
	confirmed time.Time
	phone     *phoneState

	request  *requestView
	arriving []*arriving
	port     uint16

	card  *card
	cards int
	// coming is the file from the paired phone that had a card last.
	coming *incoming
}

type phoneState struct {
	battery           int
	charging, ringing bool
}

// requestView is another person's phone that wants to send files, in the window that asks about it.
type requestView struct {
	*request
	phase requestPhase
	moved uint64
	saved []string
}

type requestPhase int

const (
	asking requestPhase = iota
	receiving
	received
	stoppedReceiving
)

// arriving is files on their way from another person's phone.
type arriving struct {
	*request
	name  string
	moved uint64
}

func newApp(s *settings, direct directNet) *app {
	a := &app{settings: s, files: newFileSharing(), server: newNearbyServer(), findable: func(bool) {}, announce: func(uint16, [][2]string) {}, keepOpening: func() {}}
	a.link = newLink(a)
	a.files.send = a.link.sendFileMessage
	a.files.phoneName = a.phoneLabel
	a.files.direct = direct
	a.files.onChange = func() { a.followFile(); a.screens.refresh() }
	a.files.onSaved = func(i *incoming) { a.finishCard(i, i.size, []string{i.saved}) }
	a.files.onFailed = a.fileFailed

	a.server.knownKey = func(id []byte) []byte { return s.phone(senders, hex.EncodeToString(id)) }
	a.server.remember = func(id, key []byte, phone string) { s.keepPhone(senders, hex.EncodeToString(id), key, phone) }
	a.server.hasRoom = hasRoom
	a.server.create = func(id []byte) (*os.File, error) {
		// Left behind if Relay was closed in the middle of a file.
		clearLeftovers(nearbyLeftover, time.Hour)
		return createHidden(".relay-n" + hex.EncodeToString(id) + ".part")
	}
	a.server.keep = keepFile
	a.server.onRequest = a.ask
	a.server.onArriving = a.followKnown

	a.sender = &sender{settings: s, blocked: func() bool { return false }, patience: 8 * time.Second, pcName: a.deviceName, tell: func(p string) { a.screens.alert(p) }, follow: a.followDelivery, show: func(j *sendJob) { a.screens.showSending(j) },
		sendToOwnPhone: a.files.deliver, ownPhone: func() (string, []byte, bool) { return a.phoneLabel(), s.pairingKey(), a.link.secure }}
	return a
}

var nearbyLeftover = regexp.MustCompile(`^\.relay-n[0-9a-f]{8}\.part$`)

// start: everything around it is there.
func (a *app) start() {
	a.clips.enable(a.settings.pairingKey() != nil)
	a.receiveNearby()
	if a.settings.pairingKey() == nil {
		a.openPairing()
	}
}

// phoneLabel is kept, so it also shows while the phone is away.
func (a *app) phoneLabel() string {
	if n := a.settings.get().PhoneName; n != "" {
		return n
	}
	return "your phone"
}

func (a *app) status() string {
	switch {
	case a.radio.trouble() != "":
		return a.radio.trouble()
	case a.link.secure:
		return "Connected to " + a.phoneLabel()
	case a.settings.pairingKey() == nil:
		return "Not paired"
	case a.needsPairing:
		return capitalized(a.phoneLabel()) + " needs pairing again"
	}
	return capitalized(a.phoneLabel()) + " isn’t nearby"
}

// The Bluetooth connection

func (a *app) connected() {
	note("Bluetooth connected, paired: %v", a.settings.pairingKey() != nil)
	if a.pairing != notPairing {
		a.tryPairing()
	} else {
		a.link.startSession()
	}
	a.stateChanged()
}

func (a *app) disconnected() {
	a.link.disconnected()
	a.files.disconnected()
}

// room: everything handed to Bluetooth is sent, so there is room for the next piece of something large.
func (a *app) room() {
	if !a.link.sendMore() {
		a.files.sendMore()
	}
}

// The pairing window

func (a *app) openPairing() {
	if a.pairing == notPairing || a.pairing == paired {
		a.pairing = lookingForPhone
	}
	if a.attempt == nil {
		t := time.NewTicker(4 * time.Second)
		a.attempt = t
		over := t.C
		go func() {
			for range over {
				onMain(func() {
					if a.attempt == t {
						a.tryPairing()
					}
				})
			}
		}()
	}
	a.screens.showPairing()
	a.tryPairing()
}

func (a *app) tryPairing() {
	if a.pairing == lookingForPhone && a.radio.isReady() {
		a.link.startPairing()
	}
}

func (a *app) answerPairing(same bool) {
	if a.pairing != comparingCodes {
		return
	}
	a.pairing = lookingForPhone
	if same {
		a.pairing, a.confirmed = confirmingOnPhone, time.Now()
	}
	a.link.confirmPairing(same)
	a.screens.refresh()
}

// pairingClosed: the user closed the window.
func (a *app) pairingClosed() {
	if a.pairing == notPairing {
		return
	}
	if a.attempt != nil {
		a.attempt.Stop()
		a.attempt = nil
	}
	was := a.pairing
	a.pairing = notPairing
	if was == comparingCodes {
		a.link.confirmPairing(false)
	}
	// While the phone's user still has to confirm, that goes on without the window.
	if !a.link.secure && a.radio.isReady() && was != confirmingOnPhone {
		a.link.startSession()
	}
	a.screens.refresh()
}

func (a *app) retrySession(in time.Duration) {
	after(in, func() {
		if !a.link.secure && a.radio.isReady() && a.pairing != lookingForPhone {
			a.link.startSession()
		}
	})
}

// linkHost

func (a *app) send(message []byte) { a.radio.send(message) }

func (a *app) applyClip(text string) {
	note("copy from the phone: %d bytes", len(text))
	a.clips.write(text, false)
}

func (a *app) applyPicture(picture []byte) {
	note("picture from the phone: %d KB", len(picture)>>10)
	a.clips.writePicture(picture)
}

func (a *app) pictureDelivered(bytes int, took time.Duration) {
	note("picture delivered: %d KB in %v", bytes>>10, took.Round(time.Millisecond))
}

func (a *app) onFileMessage(kind byte, body []byte) { a.files.onMessage(kind, body) }

func (a *app) applyCode(code string) {
	note("login code from the phone")
	a.clips.write(code, true)
}

func (a *app) beFindable(on bool) { a.findable(on) }
func (a *app) deviceName() string { return computerName() }

func (a *app) phoneName(name string) {
	if name != a.settings.get().PhoneName {
		a.settings.change(func(k *keptSettings) { k.PhoneName = name })
	}
	a.stateChanged()
}

func (a *app) phoneStatus(battery int, charging, ringing bool) {
	a.phone = &phoneState{battery, charging, ringing}
	a.screens.refresh()
}

func (a *app) pairingKey() []byte { return a.settings.pairingKey() }

func (a *app) setPairingKey(key []byte) {
	a.settings.setPairingKey(key)
	a.clips.enable(key != nil)
	a.receiveNearby()
}

func (a *app) showCode(code string) {
	if a.pairing == notPairing {
		a.link.confirmPairing(false) // the window was closed meanwhile
		return
	}
	a.pairing, a.code = comparingCodes, code
	a.screens.showPairing()
}

func (a *app) pairingEnded(ok bool) {
	note("pairing ended, success: %v", ok)
	if ok {
		a.needsPairing = false
		a.keepOpening()
	}
	if a.pairing != notPairing {
		a.pairing = lookingForPhone
		if ok {
			a.pairing = paired
		}
	}
	a.screens.refresh()
}

func (a *app) phoneNotReady() {
	if a.pairing == lookingForPhone {
		return
	}
	// Its user may still be about to confirm, also if the window here is closed already.
	soon := a.link.awaitingPhone && time.Since(a.confirmed) < 2*time.Minute
	a.needsPairing = !soon
	if soon {
		a.retrySession(2 * time.Second)
	} else {
		a.retrySession(30 * time.Second)
	}
	a.screens.refresh()
}

func (a *app) authenticationFailed() {
	a.needsPairing = true
	a.retrySession(30 * time.Second)
	a.screens.refresh()
}

func (a *app) stateChanged() {
	if a.link.secure {
		a.needsPairing = false
	} else {
		a.phone = nil
	}
	a.sender.refresh()
	a.screens.refresh()
}

func (a *app) ring() {
	if a.phone != nil {
		a.link.ring(!a.phone.ringing)
	}
}

// Files from other people's phones

// receiveNearby shows this PC to phones on the same network, or no longer.
func (a *app) receiveNearby() {
	a.server.stop()
	a.port = 0
	if k := a.settings.get(); !k.NotReceiving {
		port, err := a.server.start()
		if err != nil {
			note("can't listen for other phones: %v", err)
		}
		a.port = port
	}
	a.announceAgain()
}

// announceAgain: the network or what this PC says about itself is different.
func (a *app) announceAgain() {
	k := a.settings.get()
	about := [][2]string{{"id", k.ID}}
	if key := a.settings.pairingKey(); key != nil {
		// Only the paired phone understands this.
		about = append(about, [2]string{"p", tag("relay nearby paired", key)})
	}
	a.announce(a.port, about)
}

func (a *app) setReceiving(on bool) {
	a.settings.change(func(k *keptSettings) { k.NotReceiving = !on })
	a.receiveNearby()
	a.screens.refresh()
}

func (a *app) forgetPhones() {
	a.settings.change(func(k *keptSettings) { k.Senders = nil })
	a.screens.refresh()
}

func (a *app) follow(r *request, moved func(), end func(files []string, complete bool)) {
	x := &arriving{request: r}
	a.arriving = append(a.arriving, x)
	r.onProgress = func(name string, n uint64) {
		x.name, x.moved = name, n
		moved()
		a.screens.refresh()
	}
	r.onEnd = func(files []string, complete bool) {
		a.arriving = slices.DeleteFunc(slices.Clone(a.arriving), func(o *arriving) bool { return o == x })
		end(files, complete)
		a.screens.refresh()
	}
	a.screens.refresh()
}

func (a *app) ask(r *request) {
	note("a phone wants to send %d files, %d KB", r.count, r.size>>10)
	v := &requestView{request: r}
	a.request = v
	// The phone's user gave up, or nobody answered here.
	r.onEnd = func([]string, bool) { a.closeRequest(v) }
	a.screens.showRequest()
}

func (a *app) answerRequest(yes, always bool) {
	v := a.request
	if v == nil || v.phase != asking {
		return
	}
	if !yes {
		v.answer(answerDecline)
		a.closeRequest(v)
		return
	}
	v.phase = receiving
	a.follow(v.request, func() { v.moved = a.movedOf(v.request) }, func(files []string, complete bool) {
		note("files from another phone: %d, all: %v", len(files), complete)
		v.saved, v.phase = files, stoppedReceiving
		if a.request != v && len(files) > 0 { // its window was put away
			a.finishCard(v.request, v.size, files)
		}
		if complete {
			v.phase = received
			after(20*time.Second, func() { a.closeRequest(v) })
		}
	})
	if always {
		v.answer(answerAlways)
	} else {
		v.answer(answerAccept)
	}
}

func (a *app) movedOf(r *request) uint64 {
	for _, x := range a.arriving {
		if x.request == r {
			return x.moved
		}
	}
	return 0
}

// closeRequest hides the window that asks. Files that were accepted still arrive.
func (a *app) closeRequest(v *requestView) {
	if v == nil || a.request != v {
		return
	}
	if v.phase == asking {
		v.answer(answerDecline)
	}
	a.request = nil
	a.screens.refresh()
}

func (a *app) cancelReceiving() {
	a.files.cancelReceiving()
	for _, x := range a.arriving {
		a.dropCard(x.request)
		x.cancel()
	}
}

func (a *app) receivingLines() []string {
	all := a.files.activity()
	for _, x := range a.arriving {
		if x.name == "" {
			all = append(all, "Receiving from "+x.phone)
			continue
		}
		part := uint64(100)
		if x.size > 0 {
			part = x.moved * 100 / x.size
		}
		all = append(all, fmt.Sprintf("Receiving %s from %s: %d%%", x.name, x.phone, part))
	}
	return all
}

// What the windows show. Each is what the page in ui.html draws.

type homeView struct {
	Status    string   `json:"status"`
	Phone     string   `json:"phone"`
	Paired    bool     `json:"paired"`
	Connected bool     `json:"connected"`
	Trouble   bool     `json:"trouble"`
	Taken     bool     `json:"taken"`
	Again     bool     `json:"again"`
	Battery   int      `json:"battery"` // -1 if it isn't known
	Charging  bool     `json:"charging"`
	Ringing   bool     `json:"ringing"`
	Sending   []string `json:"sending"`
	Receiving []string `json:"receiving"`
	Nearby    bool     `json:"nearby"`
	Remembers bool     `json:"remembers"`
	Pictures  bool     `json:"pictures"`
	Login     bool     `json:"login"`
	// Blocked: Windows's firewall keeps phones from reaching this PC.
	Blocked bool   `json:"blocked"`
	Name    string `json:"name"`
}

func (a *app) homeView() homeView {
	k := a.settings.get()
	v := homeView{Status: a.status(), Phone: capitalized(a.phoneLabel()), Paired: a.settings.pairingKey() != nil, Connected: a.link.secure, Trouble: a.radio.trouble() != "",
		Taken: a.radio.taken() && !a.link.secure, Again: a.needsPairing, Battery: -1, Sending: a.sender.activity(), Receiving: a.receivingLines(), Nearby: !k.NotReceiving, Remembers: len(k.Senders) > 0, Pictures: k.Pictures, Name: a.deviceName()}
	if a.link.secure && a.phone != nil {
		v.Battery, v.Charging, v.Ringing = a.phone.battery, a.phone.charging, a.phone.ringing
	}
	return v
}

type pairView struct {
	Phase   string `json:"phase"`
	Code    string `json:"code"`
	Trouble string `json:"trouble"`
	Taken   bool   `json:"taken"`
}

func (a *app) pairView() pairView {
	v := pairView{Phase: [...]string{"waiting", "waiting", "compare", "confirming", "done"}[a.pairing], Trouble: a.radio.trouble(), Taken: a.radio.taken()}
	if a.pairing == comparingCodes {
		v.Code = a.code
	}
	return v
}

type askView struct {
	Phase  string `json:"phase"`
	Phone  string `json:"phone"`
	What   string `json:"what"`
	Code   string `json:"code"`
	Part   int    `json:"part"` // percent
	Detail string `json:"detail"`
	Files  int    `json:"files"`
}

func (a *app) askView() askView {
	r := a.request
	if r == nil {
		return askView{}
	}
	v := askView{Phase: [...]string{"asking", "receiving", "done", "stopped"}[r.phase], Phone: r.phone, What: "a file", Code: r.code, Files: len(r.saved)}
	if r.count > 1 {
		v.What = fmt.Sprintf("%d files", r.count)
	}
	v.What += " (" + bytesText(r.size) + ")"
	switch r.phase {
	case receiving:
		v.Detail = "Waiting for the phone"
		if r.moved > 0 {
			v.Detail = bytesText(r.moved) + " of " + bytesText(r.size)
		}
		if r.size > 0 {
			v.Part = int(r.moved * 100 / r.size)
		}
	case received:
		v.Detail = fmt.Sprintf("%d files in Downloads", len(r.saved))
		if len(r.saved) == 1 {
			v.Detail = filepath.Base(r.saved[0])
		}
	case stoppedReceiving:
		v.Detail = "Nothing was saved."
		if len(r.saved) > 0 {
			v.Detail = fmt.Sprintf("Saved in Downloads: %d of %d files.", len(r.saved), r.count)
		}
	}
	return v
}

type sendView struct {
	Name    string       `json:"name"`
	Size    string       `json:"size"`
	Count   int          `json:"count"`
	Hint    string       `json:"hint"`
	Shown   string       `json:"shown"`
	Devices []deviceView `json:"devices"`
}

type deviceView struct {
	ID      string `json:"id"`
	Name    string `json:"name"`
	Detail  string `json:"detail"`
	Enabled bool   `json:"enabled"`
	// State is empty until files were sent there.
	State string `json:"state"`
	Part  int    `json:"part"`
	Code  string `json:"code"`
	Text  string `json:"text"`
	Tip   string `json:"tip"`
	Over  bool   `json:"over"`
}

func (j *sendJob) view() sendView {
	v := sendView{Name: j.name(), Size: bytesText(j.size), Count: len(j.files), Hint: j.hint(), Shown: j.shown, Devices: []deviceView{}}
	for _, d := range j.devices {
		x := deviceView{ID: d.id, Name: d.name, Detail: d.detail, Enabled: d.enabled}
		if s := j.deliveries[d.id]; s != nil {
			x.State = [...]string{"connecting", "comparing", "waiting", "moving", "sent", "cancelled", "failed"}[s.state]
			x.Part, x.Code, x.Over = s.percent(), s.code, s.state.isOver()
			switch s.state {
			case connecting:
				x.Text = "Connecting…"
			case waiting, failed:
				x.Text = s.words
			case moving:
				x.Text = bytesText(s.moved) + " of " + bytesText(s.size)
				if s.lost {
					x.Text = "Reconnecting…"
				}
			case sent:
				x.Text = "Sent"
			case cancelled:
				x.Text = "Cancelled"
			}
			if !x.Over {
				x.Tip = s.hint
			}
		}
		v.Devices = append(v.Devices, x)
	}
	return v
}
