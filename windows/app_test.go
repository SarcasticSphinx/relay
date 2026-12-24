package main

import (
	"net"
	"os"
	"path/filepath"
	"slices"
	"strings"
	"testing"
	"time"
)

// These tests run the app itself, without its windows, with the phone's real code at the other end of “Bluetooth”.

type fakeRadio struct {
	r       *rig
	ready   bool
	problem string
	other   bool
}

func (f *fakeRadio) send(m []byte)   { f.r.send(m) }
func (f *fakeRadio) isReady() bool   { return f.ready }
func (f *fakeRadio) trouble() string { return f.problem }
func (f *fakeRadio) taken() bool     { return f.other }

type fakeClips struct {
	text    string
	secret  bool
	picture []byte
	enabled bool
}

func (c *fakeClips) write(s string, secret bool) { c.text, c.secret = s, secret }
func (c *fakeClips) writePicture(p []byte)       { c.picture = p }
func (c *fakeClips) enable(on bool)              { c.enabled = on }

type fakeScreens struct {
	job                          *sendJob
	pairings, requests, sendings int
	cards                        int
	alerts                       []string
}

func (s *fakeScreens) refresh()     {}
func (s *fakeScreens) showPairing() { s.pairings++ }
func (s *fakeScreens) showRequest() { s.requests++ }
func (s *fakeScreens) showSending(j *sendJob) {
	s.sendings++
	s.job = j
	j.onChange, j.close, j.pointed = func() {}, func() {}, func() bool { return true }
}
func (s *fakeScreens) alert(p string) { s.alerts = append(s.alerts, p) }
func (s *fakeScreens) showCard()      { s.cards++ }

type stage struct {
	a       *app
	r       *rig
	radio   *fakeRadio
	clips   *fakeClips
	screens *fakeScreens
	port    uint16
	about   [][2]string
	kept    int
}

func newStage(t *testing.T) *stage {
	s := &stage{r: newRig(t), clips: &fakeClips{}, screens: &fakeScreens{}}
	s.radio = &fakeRadio{r: s.r}
	mainly(func() {
		s.a = newApp(openSettings(t.TempDir()), &testNet{})
		s.r.link = s.a.link
		s.a.radio, s.a.clips, s.a.screens = s.radio, s.clips, s.screens
		s.a.announce = func(port uint16, about [][2]string) { s.port, s.about = port, about }
		s.a.keepOpening = func() { s.kept++ }
		s.a.sender.finder = &noPhones{}
	})
	t.Cleanup(func() { mainly(func() { s.a.server.stop() }) })
	return s
}

type noPhones struct{ all, moved []foundPhone }

func (*noPhones) start()                 {}
func (*noPhones) stop()                  {}
func (n *noPhones) phones() []foundPhone { return n.all }
func (n *noPhones) lookAgain() {
	if n.moved != nil {
		n.all = n.moved
	}
}

func (s *stage) connect() {
	s.radio.ready = true
	s.a.connected()
	s.r.settle()
}

func (s *stage) disconnect() {
	s.radio.ready = false
	s.r.queue, s.r.joined = nil, joiner{}
	s.a.disconnected()
	s.r.command("DISCONNECT")
}

func TestApp(t *testing.T) {
	s := newStage(t)
	a, r := s.a, s.r
	mainly(func() {
		a.start()
		check(t, "the first start asks for a phone", s.screens.pairings == 1 && a.pairView().Phase == "waiting" && a.status() == "Not paired")
		check(t, "the clipboard is left alone before that", !s.clips.enabled)
		check(t, "other phones can find this PC, but not that it is unpaired", s.port != 0 && len(s.about) == 1 && len(s.about[0][1]) == 16)

		r.command("ALLOW 0")
		s.connect()
		check(t, "a phone that isn't being paired is no reason to stop looking", a.pairView().Phase == "waiting")
		r.command("ALLOW 1")
		a.tryPairing()
		r.settle()
		check(t, "the code of the phone shows", a.pairView().Phase == "compare" && a.pairView().Code == r.phoneCode && r.phoneCode != "")
		a.answerPairing(false)
		r.settle()
		check(t, "a different code starts over", a.pairView().Phase == "waiting" && a.settings.pairingKey() == nil)

		r.command("ALLOW 1")
		a.tryPairing()
		r.settle()
		a.answerPairing(true)
		r.settle()
		check(t, "then the phone's user has to confirm", a.pairView().Phase == "confirming" && !a.link.secure)
		check(t, "which doesn't look like a problem meanwhile", !a.needsPairing)
		r.command("CONFIRM 1")
	})
	check(t, "and the PC notices soon", soon(5*time.Second, func() bool { r.settle(); return a.link.secure }))
	mainly(func() {
		check(t, "it says that they are connected", a.pairView().Phase == "done" && s.kept == 1 && s.clips.enabled)
		check(t, "the paired phone can recognize this PC", len(s.about) == 2 && s.about[1][0] == "p" && len(s.about[1][1]) == 16)
		a.pairingClosed()
		r.settle()
		check(t, "closing the window changes nothing", a.link.secure && a.pairing == notPairing)

		r.phoneCopies("from the phone")
		check(t, "copies arrive in the clipboard", s.clips.text == "from the phone" && !s.clips.secret)
		r.phoneGetsCode("482913")
		check(t, "login codes too, as secrets", s.clips.text == "482913" && s.clips.secret)
		r.pcCopies("from the PC")
		check(t, "and on the phone", r.phoneClip == "from the PC")
		v := a.homeView()
		check(t, "the window shows the connection", v.Connected && v.Paired && v.Status == "Connected to "+a.phoneLabel())

		s.disconnect()
		v = a.homeView()
		check(t, "and that the phone is away", !v.Connected && v.Paired && v.Battery == -1 && v.Status == capitalized(a.phoneLabel())+" isn’t nearby")
		s.radio.problem = "Bluetooth is off"
		check(t, "or that Bluetooth is off", a.status() == "Bluetooth is off")
		s.radio.problem = ""
		s.radio.other = true
		check(t, "or that another computer has it", a.homeView().Taken && a.pairView().Taken)
		s.connect()
		check(t, "but not once it is connected", !a.homeView().Taken)
		s.radio.other = false
		check(t, "they connect again by themselves", a.link.secure)

		// The phone has forgotten this PC.
		s.disconnect()
		a.settings.setPairingKey(random(32))
		s.connect()
		check(t, "a phone with another key needs pairing again", !a.link.secure && a.homeView().Again)
		s.disconnect()
	})
}

func TestAppPairingClosedEarly(t *testing.T) {
	s := newStage(t)
	a, r := s.a, s.r
	mainly(func() {
		a.start()
		r.command("ALLOW 1")
		s.connect()
		check(t, "pairing starts with the connection", a.pairView().Phase == "compare")
		a.pairingClosed()
		r.settle()
		check(t, "a window that is closed during the comparison means no", a.settings.pairingKey() == nil && a.pairing == notPairing)
		r.command("ALLOW 1")
		a.openPairing()
		r.settle()
		a.answerPairing(true)
		a.pairingClosed()
		r.settle()
		r.command("CONFIRM 1")
	})
	check(t, "one that is closed after it lets the phone's user finish", soon(5*time.Second, func() bool { r.settle(); return a.link.secure }))
}

func TestAppRequests(t *testing.T) {
	s := newStage(t)
	a := s.a
	folder := t.TempDir()
	old := downloads
	downloads = func() string { return folder }
	defer func() { downloads = old }()
	mainly(a.start)
	content := film(300_001, 5)
	file := folder + "/source"
	os.WriteFile(file, content, 0o600)
	var answers []byte
	request := func(name string) *request {
		return &request{phone: name, code: "123456", count: 2, size: 1000, answer: func(b byte) { answers = append(answers, b) }, cancel: func() {}, onEnd: func([]string, bool) {}}
	}
	mainly(func() {
		q := request("Sam’s phone")
		a.server.onRequest(q)
		v := a.askView()
		check(t, "the user is asked", s.screens.requests == 1 && v.Phase == "asking" && v.Phone == "Sam’s phone" && v.Code == "123456" && v.What == "2 files (1000 bytes)")
		a.answerRequest(true, false)
		a.answerRequest(false, false)
		check(t, "only the first answer counts", slices.Equal(answers, []byte{answerAccept}))
		q.onProgress("a.jpg", 500)
		check(t, "the window and the menu show how far it is", a.askView().Part == 50 && slices.Equal(a.receivingLines(), []string{"Receiving a.jpg from Sam’s phone: 50%"}))
		q.onEnd([]string{"C:/x/a.jpg", "C:/x/b.jpg"}, true)
		check(t, "and that it is done", a.askView().Phase == "done" && a.askView().Detail == "2 files in Downloads" && len(a.receivingLines()) == 0)
		a.closeRequest(a.request)

		q = request("Rafi’s phone")
		a.server.onRequest(q)
		a.closeRequest(a.request)
		check(t, "closing the window declines", answers[len(answers)-1] == answerDecline && a.request == nil)
		q = request("Rafi’s phone")
		a.server.onRequest(q)
		q.onEnd(nil, false)
		check(t, "it goes away when the phone gives up", a.request == nil)
		q = request("Rafi’s phone")
		a.server.onRequest(q)
		a.answerRequest(true, true)
		q.onEnd(nil, false)
		check(t, "a transfer that stopped is no success", answers[len(answers)-1] == answerAlways && a.askView().Phase == "stopped" && a.askView().Detail == "Nothing was saved.")

		port := s.port
		a.setReceiving(false)
		check(t, "receiving can be turned off", s.port == 0 && !a.homeView().Nearby)
		a.setReceiving(true)
		check(t, "and on", s.port != 0 && port != 0)

		a.sender.send([]string{file})
		check(t, "files to send open a window", s.screens.sendings == 1)
		a.sender.send([]string{folder})
		check(t, "folders can't be sent", s.screens.sendings == 1 && len(s.screens.alerts) == 1)
	})
}

func TestSenderPhoneMoved(t *testing.T) {
	s := newStage(t)
	old, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	was := foundPhone{id: "a1b2c3d4e5f60718", name: "Sam’s phone", addresses: []string{old.Addr().String()}}
	old.Close()
	now, _ := net.Listen("tcp", "127.0.0.1:0")
	defer now.Close()
	is := was
	is.addresses = []string{now.Addr().String()}
	mainly(func() { s.a.sender.finder = &noPhones{all: []foundPhone{was}, moved: []foundPhone{is}} })
	c := s.a.sender.reach(was)
	check(t, "a phone that has another address by now is found again", c != nil && c.RemoteAddr().String() == is.addresses[0])
	if c != nil {
		c.Close()
	}
	mainly(func() { s.a.sender.finder = &noPhones{} })
	check(t, "one that is gone isn't", s.a.sender.reach(was) == nil)
}

// The phone's user accepts, but at first it can't connect to this PC for the files.
func TestSenderStuck(t *testing.T) {
	s := newStage(t)
	a, folder := s.a, t.TempDir()
	file := filepath.Join(folder, "film.bin")
	os.WriteFile(file, film(3_000_001, 5), 0o600)
	phone := foundPhone{id: "a1b2c3d4e5f60718", name: "Sam", addresses: []string{"127.0.0.1:" + strings.TrimPrefix(s.r.command("OPEN")[0], "PORT ")}}
	phoneFolder := t.TempDir()
	over := make(chan []string, 1)
	go func() { over <- s.r.command("HOST - 1 late yes " + phoneFolder) }()
	mainly(func() {
		a.sender.finder = &noPhones{all: []foundPhone{phone}}
		a.sender.patience = 200 * time.Millisecond
		a.sender.blocked = func() bool { return true }
		a.sender.send([]string{file})
		a.sender.choose(s.screens.job, phone.id)
	})
	var d *delivery
	check(t, "both compare codes", soon(5*time.Second, func() bool { d = s.screens.job.deliveries[phone.id]; return d != nil && d.state == comparing }))
	mainly(func() { d.confirm() })
	check(t, "a phone that can't get through is no riddle", soon(5*time.Second, func() bool { return strings.Contains(d.hint, "Windows Firewall") }))
	check(t, "and the hint goes when it can", soon(20*time.Second, func() bool { return d.state == sent && d.hint == "" }))
	<-over
}

// The pop-up for files that arrive.
func TestCard(t *testing.T) {
	s := newStage(t)
	a := s.a
	mainly(func() {
		offer := func(name string) *incoming {
			i := &incoming{name: name, size: 200}
			a.files.incoming = i
			a.files.onChange()
			return i
		}
		over := func(i *incoming, ok bool, result byte) {
			i.saved = "C:/Downloads/" + i.name
			a.files.finishIn(i, ok, result)
		}
		i := offer("film.mp4")
		v := a.cardView()
		check(t, "a file that starts to arrive has a card", s.screens.cards == 1 && v.Phase == "moving" && v.Name == "film.mp4" && v.Size == 200)
		i.moved, i.lost = 50, true
		a.files.onChange()
		check(t, "which shows how far it is, and is the same one", s.screens.cards == 1 && a.cardView().Moved == 50 && a.cardView().Lost && a.cardView().ID == v.ID)
		over(i, true, 0)
		check(t, "and that it is there", s.screens.cards == 2 && a.cardView().Phase == "arrived" && a.cardView().ID == v.ID && a.card.files[0] == "C:/Downloads/film.mp4")
		a.cardLeft()
		check(t, "then it goes", a.card == nil && a.cardView().Phase == "gone")

		i = offer("film.mp4")
		was := a.cardView().ID
		a.cardLeft()
		check(t, "a card that was put away stays away", a.card.aside)
		n := s.screens.cards
		i.moved = 100
		a.files.onChange()
		check(t, "while the file carries on", s.screens.cards == n)
		over(i, true, 0)
		check(t, "but a new one says that it is there", s.screens.cards == n+1 && a.cardView().Phase == "arrived" && a.cardView().ID != was && !a.card.aside)

		over(offer("big.iso"), false, fileFull)
		check(t, "it says when there is no room", a.cardView().Phase == "problem" && strings.Contains(a.cardView().Name, "enough space"))
		over(offer("a.txt"), false, fileFailed)
		check(t, "or when it didn't work", a.cardView().Phase == "problem" && strings.Contains(a.cardView().Name, "receive"))
		offer("a.txt")
		a.cancelReceiving()
		check(t, "but not when the user cancelled it here", a.cardView().Phase == "gone")
		i = offer("a.txt")
		i.cancelled = true
		over(i, false, fileFailed)
		check(t, "or on the phone", a.cardView().Phase == "gone")

		r := &request{phone: "Sam", count: 2, size: 1000, answer: func(byte) {}, onEnd: func([]string, bool) {}}
		r.cancel = func() { r.onEnd(nil, false) }
		a.server.onArriving(r)
		r.onProgress("a.jpg", 500)
		check(t, "files from a phone that is always accepted have one, too", a.cardView().Phase == "moving" && a.cardView().Name == "2 files from Sam" && a.cardView().Moved == 500)
		r.onEnd([]string{"C:/x/a.jpg", "C:/x/b.jpg"}, true)
		check(t, "for all of them together", a.cardView().Phase == "arrived" && a.cardView().Name == "2 files" && a.cardView().Files == 2)
		a.server.onArriving(r)
		r.onEnd([]string{"C:/x/a.jpg"}, false)
		check(t, "and it tells when some are missing", a.cardView().Phase == "problem" && strings.Contains(a.cardView().Name, "1 of 2"))
		a.server.onArriving(r)
		a.cancelReceiving()
		check(t, "unless that was the user's wish", a.cardView().Phase == "gone")

		a.server.onRequest(r)
		a.answerRequest(true, false)
		a.closeRequest(a.request)
		r.onEnd([]string{"C:/x/a.jpg", "C:/x/b.jpg"}, true)
		check(t, "accepted files whose window was put away end with a card", a.cardView().Phase == "arrived" && a.cardView().Files == 2)
	})
}

// The same pop-up for files that go to a phone.
func TestCardSending(t *testing.T) {
	s := newStage(t)
	a := s.a
	mainly(func() {
		closed := &sendJob{onChange: func() {}}
		offer := func() *delivery {
			d := newDelivery([]string{"C:/x/film.mp4"}, []uint64{200}, "Pixel 8a")
			d.onChange = func() { a.sender.changed(d, closed) }
			return d
		}
		d := offer()
		d.become(waiting, "Unlock Pixel 8a to start.")
		check(t, "files that wait have no card yet", a.card == nil)
		d.progress(50, false)
		v := a.cardView()
		check(t, "files that go have a card", s.screens.cards == 1 && v.Phase == "moving" && v.Name == "film.mp4" && v.To == "Pixel 8a" && v.Moved == 50)
		d.progress(120, true)
		check(t, "which shows how far they are", s.screens.cards == 1 && a.cardView().Moved == 120 && a.cardView().Lost)
		d.become(sent, "")
		check(t, "and that they are there", a.cardView().Phase == "arrived" && a.cardView().ID == v.ID && a.cardView().Files == 0)
		a.cardLeft()

		d = offer()
		d.progress(50, false)
		a.cardLeft()
		n := s.screens.cards
		d.progress(100, false)
		check(t, "one that was put away stays away", s.screens.cards == n && a.card.aside)
		d.become(sent, "")
		check(t, "until they are there", s.screens.cards == n+1 && a.cardView().Phase == "arrived" && a.cardView().To == "Pixel 8a")
		a.cardLeft()

		alerts := len(s.screens.alerts)
		d = offer()
		d.progress(50, false)
		d.become(failed, "Pixel 8a stopped the transfer.")
		check(t, "it says what went wrong, once", a.cardView().Phase == "problem" && a.cardView().Name == "Pixel 8a stopped the transfer." && len(s.screens.alerts) == alerts)
		a.cardLeft()
		d = offer()
		d.become(failed, "Pixel 8a didn’t accept.")
		check(t, "and what never started is told as before", a.card == nil && len(s.screens.alerts) == alerts+1)
		d = offer()
		d.progress(50, false)
		d.become(cancelled, "")
		check(t, "nothing is said about cancelled ones", a.cardView().Phase == "gone")
		a.cardLeft()

		d = offer()
		d.progress(50, false)
		a.files.incoming = &incoming{name: "a.jpg", size: 10}
		a.files.onChange()
		d.become(sent, "")
		check(t, "files that arrive keep their card when others have gone", a.cardView().Phase == "moving" && a.cardView().Name == "a.jpg")
	})
}
