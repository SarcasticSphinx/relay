package main

import (
	"unsafe"

	"golang.org/x/sys/windows"
)

var (
	shell32         = windows.NewLazySystemDLL("shell32.dll")
	notifyIcon      = shell32.NewProc("Shell_NotifyIconW")
	createIcon      = user32.NewProc("CreateIconFromResourceEx")
	destroyIcon     = user32.NewProc("DestroyIcon")
	metricsForDPI   = user32.NewProc("GetSystemMetricsForDpi")
	dpiForSystem    = user32.NewProc("GetDpiForSystem")
	createPopupMenu = user32.NewProc("CreatePopupMenu")
	appendMenu      = user32.NewProc("AppendMenuW")
	trackPopupMenu  = user32.NewProc("TrackPopupMenuEx")
	destroyMenu     = user32.NewProc("DestroyMenu")
)

const (
	wmTray                                 = wmApp + 1
	traySelect, trayKey, trayMenu, trayMsg = 0x400, 0x401, 0x7B, 0x405
)

// tray is Relay's icon at the end of the taskbar. Used on the main thread.
type tray struct {
	window uintptr
	icon   uintptr
	// drawn is how the icon looks, tip what it says.
	drawn [3]int
	tip   string
	there bool
	// onNotice: the user clicked the message that came last.
	onNotice func()
}

type trayData struct {
	size                uint32
	window              uintptr
	id, flags, callback uint32
	icon                uintptr
	tip                 [128]uint16
	state, stateMask    uint32
	info                [256]uint16
	version             uint32
	title               [64]uint16
	infoFlags           uint32
	guid                windows.GUID
	balloonIcon         uintptr
}

func fill16(to []uint16, s string) {
	u := windows.StringToUTF16(s)
	if len(u) > len(to) {
		u = append(u[:len(to)-1:len(to)-1], 0)
	}
	copy(to, u)
}

const (
	trayAdd, trayModify, trayDelete, trayVersion = 0, 1, 2, 4
	hasMessage, hasIcon, hasTip, hasInfo         = 0x1, 0x2, 0x4, 0x10
	showsTip                                     = 0x80
)

func (t *tray) tell(what uintptr, d *trayData) bool {
	d.size, d.window, d.id = uint32(unsafe.Sizeof(*d)), t.window, 1
	r, _, _ := notifyIcon.Call(what, uintptr(unsafe.Pointer(d)))
	return r != 0
}

// show draws the icon again if it has to look different.
func (t *tray) show(connected bool, tip string) {
	dpi, _, _ := dpiForSystem.Call()
	const smallIcon = 49
	size, _, _ := metricsForDPI.Call(smallIcon, dpi)
	look := [3]int{int(size), 0, 0}
	if connected {
		look[1] = 1
	}
	if darkTaskbar() {
		look[2] = 1
	}
	if t.there && look == t.drawn && tip == t.tip {
		return
	}
	old := t.icon
	if t.icon == 0 || look != t.drawn {
		opacity := .45
		if connected {
			opacity = 1
		}
		b := logoIcon(look[0], look[2] == 1, opacity)
		t.icon, _, _ = createIcon.Call(uintptr(unsafe.Pointer(&b[0])), uintptr(len(b)), 1, 0x30000, size, size, 0)
	}
	d := &trayData{flags: hasMessage | hasIcon | hasTip | showsTip, callback: wmTray, icon: t.icon}
	fill16(d.tip[:], tip)
	if t.there {
		t.tell(trayModify, d)
	} else if t.there = t.tell(trayAdd, d); t.there {
		t.tell(trayVersion, &trayData{version: 4})
	}
	t.drawn, t.tip = look, tip
	if old != 0 && old != t.icon {
		destroyIcon.Call(old)
	}
}

// again: the taskbar has started anew and forgot all icons.
func (t *tray) again() {
	tip, connected := t.tip, t.drawn[1] == 1
	t.there = false
	t.show(connected, tip)
}

func (t *tray) remove() {
	if t.there {
		t.tell(trayDelete, &trayData{})
		t.there = false
	}
}

var notificationState = shell32.NewProc("SHQueryUserNotificationState")

// undisturbed: a game has the whole screen, or a presentation is on, which nothing should cover. Other apps that fill the screen
// don't count: Windows holds its own notifications back there, and nobody would hear of the file.
func undisturbed() bool {
	const game, presenting = 3, 4
	state := uint32(0)
	notificationState.Call(uintptr(unsafe.Pointer(&state)))
	return state == game || state == presenting
}

// notice shows a message of Windows's own kind for a moment.
func (t *tray) notice(title, text string, clicked func()) {
	const respectQuietTime = 0x80
	d := &trayData{flags: hasInfo, infoFlags: respectQuietTime}
	fill16(d.title[:], title)
	fill16(d.info[:], text)
	t.onNotice = clicked
	t.tell(trayModify, d)
}

type menuItem struct {
	title string
	// do is nil for a line that only says something. A line without a title separates.
	do func()
	on bool
}

// popUp shows a menu at the pointer and does what was chosen.
func popUp(window uintptr, x, y int32, items []menuItem) {
	const separator, grey, checked = 0x800, 0x1, 0x8
	menu, _, _ := createPopupMenu.Call()
	defer destroyMenu.Call(menu)
	for i, item := range items {
		flags := uintptr(0)
		switch {
		case item.title == "":
			flags = separator
		case item.do == nil:
			flags = grey
		case item.on:
			flags = checked
		}
		appendMenu.Call(menu, flags, uintptr(i+1), uintptr(unsafe.Pointer(text16(menuText(item.title)))))
	}
	// Without this the menu stays when the user clicks somewhere else.
	setForeground.Call(window)
	const returnChoice, rightButton, bottomAlign = 0x100, 0x2, 0x20
	chosen, _, _ := trackPopupMenu.Call(menu, returnChoice|rightButton|bottomAlign, uintptr(x), uintptr(y), window, 0)
	postMessage.Call(window, 0, 0, 0)
	if n := int(chosen); n > 0 && n <= len(items) && items[n-1].do != nil {
		items[n-1].do()
	}
}
