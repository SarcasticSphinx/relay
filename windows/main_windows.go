package main

import (
	_ "embed"
	"encoding/json"
	"errors"
	"fmt"
	"os"
	"os/exec"
	"path/filepath"
	"runtime"
	"slices"
	"strconv"
	"strings"
	"sync"
	"time"
	"unsafe"

	"golang.org/x/sys/windows"
)

//go:embed ui/steps.txt
var guideSteps string

//go:embed ui/scenes.txt
var guideScenes string

var (
	findWindow         = user32.NewProc("FindWindowW")
	sendMessageTimeout = user32.NewProc("SendMessageTimeoutW")
	allowForeground    = user32.NewProc("AllowSetForegroundWindow")
	windowProcess      = user32.NewProc("GetWindowThreadProcessId")
	oleInitialize      = windows.NewLazySystemDLL("ole32.dll").NewProc("OleInitialize")
	registerMessage    = user32.NewProc("RegisterWindowMessageW")
)

func main() {
	runtime.LockOSThread() // the windows belong to this thread
	var files []string
	quiet, again := false, false
	for _, a := range os.Args[1:] {
		switch a {
		case "--allow-firewall":
			if allowInFirewall() != nil {
				os.Exit(1)
			}
			return
		case "--quiet":
			quiet = true
		case "--again":
			again = true
		case "--send":
		default:
			if path, err := filepath.Abs(a); err == nil && !strings.HasPrefix(a, "--") {
				files = append(files, path)
			}
		}
	}
	if again {
		time.Sleep(2 * time.Second) // the one before is about to end
	}
	local, err := windows.KnownFolderPath(windows.FOLDERID_LocalAppData, 0)
	if err != nil {
		local = os.TempDir()
	}
	dataFolder = filepath.Join(local, "Relay")
	if f := os.Getenv("RELAY_DATA"); f != "" {
		dataFolder = f // for trying things out next to the usual Relay
	}
	name := "Relay-" + strings.ToLower(strings.NewReplacer(`\`, "/", ":", "").Replace(dataFolder))
	if _, err := windows.CreateMutex(nil, false, text16(`Local\`+name)); errors.Is(err, windows.ERROR_ALREADY_EXISTS) {
		handOver(name, files, quiet)
		return
	}
	os.MkdirAll(dataFolder, 0o700)
	startLog()
	onMain = queueForMain
	oleInitialize.Call(0) // files can't be dropped without it
	u := &ui{restarted: again, started: time.Now()}
	u.run(name, files, quiet)
}

// handOver gives the files to the Relay that runs already, or lets it show its window.
func handOver(name string, files []string, quiet bool) {
	if quiet {
		return
	}
	for range 50 {
		w, _, _ := findWindow.Call(uintptr(unsafe.Pointer(text16(mainClass))), uintptr(unsafe.Pointer(text16(name))))
		if w == 0 {
			time.Sleep(100 * time.Millisecond) // it is only starting
			continue
		}
		var process uint32
		windowProcess.Call(w, uintptr(unsafe.Pointer(&process)))
		allowForeground.Call(uintptr(process))
		if files == nil {
			files = []string{}
		}
		b, _ := json.Marshal(files)
		data := copied{size: uint32(len(b)), data: unsafe.Pointer(&b[0])}
		var result uintptr
		sendMessageTimeout.Call(w, wmCopyData, 0, uintptr(unsafe.Pointer(&data)), 0, 10_000, uintptr(unsafe.Pointer(&result)))
		return
	}
}

type copied struct {
	kind uintptr
	size uint32
	data unsafe.Pointer
}

const wmCopyData, wmEndSession, wmPower, wmClipboard = 0x4A, 0x16, 0x218, 0x31D

// startLog writes what happens to a file: lengths and states only, never what was copied or the names of files.
func startLog() {
	path := filepath.Join(dataFolder, "relay.log")
	if i, err := os.Stat(path); err == nil && i.Size() > 1<<20 {
		os.Rename(path, path+".old")
	}
	f, err := os.OpenFile(path, os.O_CREATE|os.O_APPEND|os.O_WRONLY, 0o600)
	if err != nil {
		return
	}
	var mu sync.Mutex
	note = func(format string, v ...any) {
		mu.Lock()
		defer mu.Unlock()
		fmt.Fprintf(f, "%s "+format+"\r\n", append([]any{time.Now().Format("2006-01-02 15:04:05.000")}, v...)...)
	}
	// What Go says when the program breaks goes there, too.
	windows.SetStdHandle(windows.STD_ERROR_HANDLE, windows.Handle(f.Fd()))
	os.Stderr = f
	note("Relay %s starts", appVersion)
}

// appVersion is set when it is built.
var appVersion = "0"

// ui is the windows, the icon and the menu.
type ui struct {
	app         *app
	bluetooth   *bluetooth
	clipboard   *clipboard
	screenshots *screenshots
	network     *phoneNetwork
	tray        tray
	main        uintptr

	home, pair, ask, guide, card *pageWindow
	announced                    *announcement
	addresses                    string
	blocked                      bool
	started                      time.Time
	restarted, unable            bool
	// Files that Explorer hands over one by one
	pending  []string
	collects *time.Timer
}

var relayUI *ui

func (u *ui) run(name string, files []string, quiet bool) {
	relayUI = u
	taskbarAgain, _, _ := registerMessage.Call(uintptr(unsafe.Pointer(text16("TaskbarCreated"))))
	const black = 4 // which is transparent where Windows looks at that
	seen, _, _ := getStockObject.Call(black)
	newClass(windowClass, brush(), pageWindowProc)
	newClass(cardClass, seen, pageWindowProc)
	newClass(mainClass, 0, func(h uintptr, id uint32, w, l uintptr) uintptr {
		switch {
		case id == wmApp:
			runQueue()
			return 0
		case id == wmTray:
			u.trayEvent(uint32(l)&0xffff, int32(int16(w)), int32(int16(w>>16)))
			return 0
		case id == wmClipboard:
			onMain(func() { u.clipboard.changed() })
			return 0
		case id == wmCopyData:
			d := *(**copied)(unsafe.Pointer(&l))
			if d != nil && d.size > 0 && d.size < 64<<20 {
				var files []string
				if json.Unmarshal(slices.Clone(unsafe.Slice((*byte)(d.data), d.size)), &files) == nil {
					onMain(func() { u.collect(files) })
				}
			}
			return 1
		case id == wmPower:
			const resumed = 0x12
			if w == resumed {
				note("awake again")
				onMain(func() {
					if tryOut == "" {
						u.bluetooth.look()
					}
				})
			}
			return 1
		case id == wmSettingChange:
			onMain(u.refresh)
		case id == wmEndSession && w != 0:
			u.end()
			return 0
		case id == wmClose: // from the installer
			onMain(u.quit)
			return 0
		case id == wmDestroy:
			postQuit.Call(0)
			return 0
		case uintptr(id) == taskbarAgain:
			onMain(u.tray.again)
			return 0
		}
		r, _, _ := defWindowProc.Call(h, uintptr(id), w, l)
		return r
	})
	instance, _, _ := getModuleHandle.Call(0)
	u.main, _, _ = createWindow.Call(0, uintptr(unsafe.Pointer(text16(mainClass))), uintptr(unsafe.Pointer(text16(name))), 0, 0, 0, 0, 0, 0, 0, instance, 0)
	u.tray.window = u.main
	mainQueue.Lock()
	mainQueue.window = u.main
	mainQueue.Unlock()
	onMain(func() { u.start(files, quiet) })
	runMessages()
}

func (u *ui) start(files []string, quiet bool) {
	s := openSettings(dataFolder)
	u.network = newPhoneNetwork()
	a := newApp(s, u.network)
	u.app = a
	u.bluetooth = newBluetooth()
	u.clipboard = newClipboard(u.main)
	a.radio, a.clips, a.screens = u.bluetooth, u.clipboard, u
	a.files.addresses = localAddresses
	a.findable = new(beacon).set
	a.keepOpening = func() { setOpensAtLogin(true) }
	a.announce = func(port uint16, about [][2]string) {
		u.announced.end()
		u.announced = nil
		if port != 0 {
			u.announced = announce(computerName(), port, about)
		}
	}
	finder := newFinder()
	finder.onChange = a.sender.refresh
	a.sender.finder = finder
	a.sender.blocked = func() bool { return u.blocked }
	u.clipboard.pictures = func() bool { return s.get().Pictures }
	u.clipboard.onCopy = func(text string) {
		note("copied here: %d bytes", len(text))
		a.link.localCopy(text)
	}
	u.clipboard.onPicture = func(p []byte) {
		note("picture copied here: %d KB", len(p)>>10)
		a.link.localPicture(p)
	}
	u.screenshots = &screenshots{folder: screenshotFolder, onPicture: func(p []byte) {
		if s.pairingKey() != nil {
			note("new screenshot: %d KB", len(p)>>10)
			a.link.localPicture(p)
		}
	}}
	u.screenshots.watch(s.get().Pictures)
	u.bluetooth.onReady, u.bluetooth.onDisconnected, u.bluetooth.onRoom = a.connected, a.disconnected, a.room
	u.bluetooth.onMessage = func(m []byte) { a.link.onMessage(m) }
	u.bluetooth.onProblem = u.refresh
	u.addresses = strings.Join(localAddresses(), " ")
	u.refresh()
	if tryOut == "" {
		u.bluetooth.start()
	}
	a.start()
	u.watchNetwork()
	u.checkFirewall()
	go watchFirewall(func() { onMain(u.checkFirewall) })
	if len(files) > 0 {
		u.collect(files)
	} else if !quiet && s.pairingKey() != nil {
		u.showHome()
	}
}

// watchNetwork: phones have to hear about this PC again when it is in another network.
func (u *ui) watchNetwork() {
	go func() {
		for range time.Tick(15 * time.Second) {
			now := strings.Join(localAddresses(), " ")
			onMain(func() {
				if now != u.addresses {
					note("this PC is in another network")
					u.addresses = now
					u.app.announceAgain()
					u.checkFirewall()
				}
			})
		}
	}()
}

func (u *ui) checkFirewall() {
	go func() {
		blocked := firewallBlocks()
		onMain(func() {
			if blocked != u.blocked {
				u.blocked = blocked
				u.refresh()
			}
		})
	}()
}

// collect waits a moment, because Explorer starts Relay once for each file.
func (u *ui) collect(files []string) {
	if len(files) == 0 {
		if u.app.pairing != notPairing || u.app.settings.pairingKey() == nil {
			u.app.openPairing()
		} else {
			u.showHome()
		}
		return
	}
	u.pending = append(u.pending, files...)
	if u.collects != nil {
		u.collects.Stop()
	}
	u.collects = after(300*time.Millisecond, func() {
		if files := u.pending; len(files) > 0 {
			u.pending = nil
			u.app.sender.send(files)
		}
	})
}

// end tidies up before Relay quits.
func (u *ui) end() {
	u.tray.remove()
	if u.app != nil {
		u.announced.end()
		u.app.sender.cancelAll()
		u.app.cancelReceiving()
		u.network.leaveNow()
	}
	note("Relay ends")
}

// startAgain ends this Relay for another one, which shows its window.
func (u *ui) startAgain() {
	note("starts again")
	if err := exec.Command(ownPath(), "--again").Start(); err == nil {
		u.quit()
	}
}

func (u *ui) quit() {
	for _, w := range openWindows() {
		w.close()
	}
	u.end()
	destroyWindow.Call(u.main)
}

// The icon

func (u *ui) trayEvent(event uint32, x, y int32) {
	onMain(func() {
		switch event {
		case traySelect, trayKey:
			u.collect(nil)
		case trayMenu:
			popUp(u.main, x, y, u.menu())
		case trayMsg:
			if f := u.tray.onNotice; f != nil {
				u.tray.onNotice = nil
				f()
			}
		}
	})
}

func (u *ui) menu() []menuItem {
	a := u.app
	v := a.homeView()
	line := menuItem{}
	items := []menuItem{{title: "Open Relay", do: u.showHome}, line, {title: v.Status}}
	if v.Battery >= 0 {
		s := fmt.Sprintf("Battery: %d%%", v.Battery)
		if v.Charging {
			s += ", charging"
		}
		ring := "Ring " + a.phoneLabel()
		if v.Ringing {
			ring = "Stop ringing"
		}
		items = append(items, menuItem{title: s}, menuItem{title: ring, do: a.ring})
	}
	for _, s := range v.Sending {
		items = append(items, menuItem{title: s})
	}
	if len(v.Sending) > 0 {
		items = append(items, menuItem{title: "Stop sending", do: a.sender.cancelAll})
	}
	for _, s := range v.Receiving {
		items = append(items, menuItem{title: s})
	}
	if len(v.Receiving) > 0 {
		items = append(items, menuItem{title: "Stop receiving", do: a.cancelReceiving})
	}
	pair := "Pair with a different phone…"
	if !v.Paired {
		pair = "Pair with phone…"
	}
	login := opensAtLogin()
	return append(items, menuItem{title: "Send files…", do: u.chooseFiles}, menuItem{title: "Open Downloads", do: func() { openLink(downloads()) }}, line, menuItem{title: pair, do: a.openPairing}, menuItem{title: "How to connect…", do: u.showGuide}, line,
		menuItem{title: "Receive from other phones", do: func() { a.setReceiving(!v.Nearby) }, on: v.Nearby},
		menuItem{title: "Open when you sign in to Windows", do: func() { setOpensAtLogin(!login); u.refresh() }, on: login}, line, menuItem{title: "Quit Relay", do: u.quit})
}

func menuText(s string) string { return strings.ReplaceAll(s, "&", "&&") }

func (u *ui) chooseFiles() { chooseFiles(0, func(files []string) { u.app.sender.send(files) }) }

// The windows

// open shows a window, or tells the user why there can't be one.
func (u *ui) open(w *pageWindow, title string) bool {
	if w.open(title) {
		return true
	}
	if !u.unable {
		u.unable = true
		go func() {
			runtime.LockOSThread()
			const okCancel, warning, foreground, ok = 0x1, 0x30, 0x10000, 1
			r, _ := windows.MessageBox(0, text16("Relay needs Microsoft Edge WebView2 to show its windows. Most PCs have it already.\n\nOpen the page where Microsoft offers it?"), text16("Relay"), okCancel|warning|foreground)
			onMain(func() { u.unable = false })
			if r == ok {
				openLink("https://developer.microsoft.com/microsoft-edge/webview2/#download")
			}
		}()
	}
	return false
}

// browserFailed: the library that shows the pages stops the program after this. So another one starts, but not again and again.
func browserFailed(err error) {
	note("the windows can't go on: %v", err)
	if u := relayUI; u != nil && !(u.restarted && time.Since(u.started) < time.Minute) {
		u.tray.remove()
		exec.Command(ownPath(), "--again", "--quiet").Start()
	}
}

func (u *ui) refresh() {
	if u.app == nil {
		return
	}
	u.tray.show(u.app.link.secure, "Relay: "+u.app.status())
	for _, w := range openWindows() {
		w.refresh()
	}
	if u.app.request == nil && u.ask != nil {
		u.ask.close()
	}
}

func (u *ui) showHome() {
	u.checkFirewall()
	if u.home != nil {
		u.home.toFront()
		return
	}
	w := &pageWindow{view: "home", width: 400, height: 560, corner: true}
	w.state = func() any {
		v := u.app.homeView()
		v.Login, v.Blocked = opensAtLogin(), u.blocked
		return v
	}
	w.onClose = func() { u.home = nil }
	w.onMessage = u.homeMessage
	u.home = w
	if !u.open(w, "Relay") {
		u.home = nil
	}
}

func (u *ui) homeMessage(m pageMessage) {
	a := u.app
	switch m.Do {
	case "ring":
		a.ring()
	case "pair":
		a.openPairing()
	case "bluetooth":
		openLink("ms-settings:bluetooth")
	case "downloads":
		openLink(downloads())
	case "guide":
		u.showGuide()
	case "firewall":
		u.allowFirewall()
	case "choose":
		u.chooseFiles()
	case "drop":
		a.sender.send(m.files)
	case "stopSending":
		a.sender.cancelAll()
	case "stopReceiving":
		a.cancelReceiving()
	case "forget":
		a.forgetPhones()
	case "set":
		switch m.Name {
		case "nearby":
			a.setReceiving(m.On)
		case "pictures":
			a.settings.change(func(k *keptSettings) { k.Pictures = m.On })
			u.screenshots.watch(m.On)
		case "login":
			setOpensAtLogin(m.On)
		}
		u.refresh()
	}
}

func (u *ui) showPairing() {
	if u.pair != nil {
		u.pair.refresh()
		u.pair.toFront()
		return
	}
	w := &pageWindow{view: "pair", width: 420, height: 300, corner: true}
	w.state = func() any { return u.app.pairView() }
	w.onClose = func() { u.pair = nil; u.app.pairingClosed() }
	w.onMessage = func(m pageMessage) {
		switch m.Do {
		case "matches", "different":
			u.app.answerPairing(m.Do == "matches")
		default:
			u.homeMessage(m)
		}
	}
	u.pair = w
	if !u.open(w, "Pair with phone") {
		u.pair = nil
		u.app.pairingClosed()
	}
}

func (u *ui) showGuide() {
	if u.guide != nil {
		u.guide.toFront()
		return
	}
	w := &pageWindow{view: "guide", width: 660, height: 620, resizable: true, corner: true}
	w.state = func() any { return map[string]string{"steps": guideSteps, "scenes": guideScenes} }
	w.onClose = func() { u.guide = nil }
	w.onMessage = func(pageMessage) {}
	u.guide = w
	if !u.open(w, "How to connect") {
		u.guide = nil
	}
}

func (u *ui) showRequest() {
	if u.ask != nil {
		u.ask.close()
	}
	r := u.app.request
	w := &pageWindow{view: "ask", width: 400, height: 210, quiet: true, corner: true}
	w.state = func() any { return u.app.askView() }
	w.onClose = func() { u.ask = nil; u.app.closeRequest(r) }
	w.onMessage = func(m pageMessage) {
		switch m.Do {
		case "accept":
			u.app.answerRequest(true, m.On)
		case "decline":
			u.app.answerRequest(false, false)
		case "cancel":
			r.cancel()
		case "reveal":
			if len(r.saved) > 0 {
				reveal(r.saved[0])
			}
			w.close()
		}
	}
	u.ask = w
	if !u.open(w, "Relay") {
		u.ask = nil
		u.app.closeRequest(r)
		return
	}
	const asterisk = 0x40
	messageBeep.Call(asterisk)
}

func (u *ui) showSending(j *sendJob) {
	w := &pageWindow{view: "send", width: 440, height: 250, corner: true}
	w.state = func() any { return j.view() }
	w.onClose = func() { u.app.sender.closed(j) }
	j.onChange, j.close, j.pointed = w.refresh, w.close, w.pointed
	w.onMessage = func(m pageMessage) {
		switch m.Do {
		case "ready":
			go func() {
				if address, thumbnail := filePicture(j.files[0]); address != "" {
					onMain(func() { w.run(fmt.Sprintf(`picture(%q,%v)`, address, thumbnail)) })
				}
			}()
		case "send":
			u.app.sender.choose(j, m.ID)
		case "confirm":
			if d := j.deliveries[m.ID]; d != nil {
				d.confirm()
			}
		case "cancel":
			if d := j.deliveries[m.ID]; d != nil {
				d.cancel()
			}
		}
	}
	if !u.open(w, "Send with Relay") {
		u.app.sender.closed(j)
	}
}

func (u *ui) alert(problem string) { alert(problem) }

// showCard shows the card for files on their way, or what is new on it.
func (u *ui) showCard() {
	c := u.app.card
	if u.card != nil {
		u.card.refresh()
		return
	}
	if c == nil || c.aside || c.phase == cardGone {
		return
	}
	if undisturbed() {
		switch {
		case c.phase == cardArrived && c.to == "":
			u.tray.notice(c.name, "Saved to Downloads", func() { reveal(c.files[0]) })
		case c.phase == cardProblem:
			u.tray.notice("Relay", c.name, func() {})
		}
		return
	}
	w := &pageWindow{view: "card", width: 416, height: 116, quiet: true, card: true}
	w.state = func() any { return u.app.cardView() }
	w.onClose = func() { u.card = nil; u.app.cardLeft() }
	w.onMessage = func(m pageMessage) {
		c := u.app.card
		if c == nil || m.ID != strconv.Itoa(c.id) {
			return // from the one before
		}
		switch m.Do {
		case "gone":
			w.close()
		case "open", "folder":
			if len(c.files) == 0 {
			} else if m.Do == "open" {
				openLink(c.files[0])
			} else {
				reveal(c.files[0])
			}
		}
	}
	u.card = w
	if !w.open("Relay") {
		u.card = nil
		u.app.cardLeft()
	}
}
