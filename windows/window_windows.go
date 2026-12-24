package main

import (
	_ "embed"
	"encoding/base64"
	"encoding/json"
	"math"
	"path/filepath"
	"runtime"
	"slices"
	"strings"
	"sync"
	"syscall"
	"time"
	"unsafe"

	"github.com/wailsapp/go-webview2/pkg/edge"
	"github.com/wailsapp/go-webview2/webviewloader"
	"golang.org/x/sys/windows"
	"golang.org/x/sys/windows/registry"
)

var (
	dwmapi             = windows.NewLazySystemDLL("dwmapi.dll")
	registerClass      = user32.NewProc("RegisterClassExW")
	createWindow       = user32.NewProc("CreateWindowExW")
	destroyWindow      = user32.NewProc("DestroyWindow")
	defWindowProc      = user32.NewProc("DefWindowProcW")
	getMessage         = user32.NewProc("GetMessageW")
	translateMessage   = user32.NewProc("TranslateMessage")
	dispatchMessage    = user32.NewProc("DispatchMessageW")
	postMessage        = user32.NewProc("PostMessageW")
	postQuit           = user32.NewProc("PostQuitMessage")
	showWindow         = user32.NewProc("ShowWindow")
	setWindowPos       = user32.NewProc("SetWindowPos")
	setForeground      = user32.NewProc("SetForegroundWindow")
	isIconic           = user32.NewProc("IsIconic")
	getWindowRect      = user32.NewProc("GetWindowRect")
	adjustRectForDPI   = user32.NewProc("AdjustWindowRectExForDpi")
	dpiForWindow       = user32.NewProc("GetDpiForWindow")
	monitorFromPoint   = user32.NewProc("MonitorFromPoint")
	monitorFromWindow  = user32.NewProc("MonitorFromWindow")
	getMonitorInfo     = user32.NewProc("GetMonitorInfoW")
	getCursorPos       = user32.NewProc("GetCursorPos")
	loadIcon           = user32.NewProc("LoadIconW")
	loadCursor         = user32.NewProc("LoadCursorW")
	messageBeep        = user32.NewProc("MessageBeep")
	setWindowAttribute = dwmapi.NewProc("DwmSetWindowAttribute")
	getModuleHandle    = kernel32.NewProc("GetModuleHandleW")
	setClassLong       = user32.NewProc("SetClassLongPtrW")
	dpiForMonitor      = windows.NewLazySystemDLL("shcore.dll").NewProc("GetDpiForMonitor")
	createSolidBrush   = gdi32.NewProc("CreateSolidBrush")
	createRegion       = gdi32.NewProc("CreateRectRgn")
	getStockObject     = gdi32.NewProc("GetStockObject")
	blurBehind         = dwmapi.NewProc("DwmEnableBlurBehindWindow")
)

const (
	wmDestroy, wmSize, wmClose, wmMove, wmActivate = 0x02, 0x05, 0x10, 0x03, 0x06
	wmSettingChange, wmDPIChanged, wmApp           = 0x1A, 0x02E0, 0x8000
	windowClass, cardClass, mainClass              = "RelayWindow", "RelayCard", "RelayMain"
)

// mainQueue is what waits for the main thread, which is the one that owns the windows.
var mainQueue struct {
	sync.Mutex
	all    []func()
	posted bool
	// window hears that there is something to do, held stops that while a window is being made.
	window uintptr
	held   bool
}

func queueForMain(f func()) {
	q := &mainQueue
	q.Lock()
	defer q.Unlock()
	q.all = append(q.all, f)
	if !q.posted && q.window != 0 {
		q.posted = true
		postMessage.Call(q.window, wmApp, 0, 0)
	}
}

func runQueue() {
	q := &mainQueue
	for {
		q.Lock()
		if q.held || len(q.all) == 0 {
			q.posted = false
			q.Unlock()
			return
		}
		f := q.all[0]
		q.all = q.all[1:]
		q.Unlock()
		f()
	}
}

func holdQueue(on bool) {
	q := &mainQueue
	q.Lock()
	q.held = on
	again := !on && len(q.all) > 0 && !q.posted
	q.posted = q.posted || again
	q.Unlock()
	if again {
		postMessage.Call(q.window, wmApp, 0, 0)
	}
}

type point struct{ x, y int32 }

type message struct {
	window         uintptr
	id             uint32
	wparam, lparam uintptr
	time           uint32
	at             point
	_              uint32
}

func runMessages() {
	var m message
	for {
		if r, _, _ := getMessage.Call(uintptr(unsafe.Pointer(&m)), 0, 0, 0); int32(r) <= 0 {
			return
		}
		translateMessage.Call(uintptr(unsafe.Pointer(&m)))
		dispatchMessage.Call(uintptr(unsafe.Pointer(&m)))
	}
}

type classInfo struct {
	size, style                        uint32
	proc                               uintptr
	extra, windowExtra                 int32
	instance, icon, cursor, background uintptr
	menu, name                         *uint16
	smallIcon                          uintptr
}

func newClass(name string, background uintptr, proc func(window uintptr, id uint32, w, l uintptr) uintptr) {
	instance, _, _ := getModuleHandle.Call(0)
	icon, _, _ := loadIcon.Call(instance, 1)
	cursor, _, _ := loadCursor.Call(0, 32512)
	c := classInfo{proc: syscall.NewCallback(proc), instance: instance, icon: icon, smallIcon: icon, cursor: cursor, background: background, name: text16(name)}
	c.size = uint32(unsafe.Sizeof(c))
	registerClass.Call(uintptr(unsafe.Pointer(&c)))
}

// darkApps is Windows's setting for apps, darkTaskbar the one for the taskbar.
func darkApps() bool    { return theme("AppsUseLightTheme") }
func darkTaskbar() bool { return theme("SystemUsesLightTheme") }

func theme(name string) bool {
	k, err := registry.OpenKey(registry.CURRENT_USER, `Software\Microsoft\Windows\CurrentVersion\Themes\Personalize`, registry.QUERY_VALUE)
	if err != nil {
		return false
	}
	defer k.Close()
	v, _, err := k.GetIntegerValue(name)
	return err == nil && v == 0
}

// textScale is the size of text in percent, from Windows's settings for accessibility. The page grows with it, so its window has to.
func textScale() int {
	k, err := registry.OpenKey(registry.CURRENT_USER, `Software\Microsoft\Accessibility`, registry.QUERY_VALUE)
	if err != nil {
		return 100
	}
	defer k.Close()
	v, _, err := k.GetIntegerValue("TextScaleFactor")
	if err != nil {
		return 100
	}
	return max(100, min(int(v), 225))
}

func ground() (r, g, b uint8) {
	if darkApps() {
		return 0x17, 0x19, 0x1f
	}
	return 0xed, 0xed, 0xf6
}

func brush() uintptr {
	r, g, b := ground()
	h, _, _ := createSolidBrush.Call(uintptr(r) | uintptr(g)<<8 | uintptr(b)<<16)
	return h
}

//go:embed ui/ui.html
var page string

// Google Sans Flex, which Android uses, for Latin letters. Windows's own font has the others.
//
//go:embed ui/font-latin.woff2
var fontLatin []byte

//go:embed ui/font-latin-ext.woff2
var fontMore []byte

// pageWithFonts is the page as the windows load it. It can't load anything itself.
var pageWithFonts = sync.OnceValue(func() string {
	face := func(font []byte, letters string) string {
		return `@font-face { font-family: "Google Sans Flex"; font-weight: 400 600; src: url(data:font/woff2;base64,` + base64.StdEncoding.EncodeToString(font) + `) format("woff2"); unicode-range: ` + letters + `; }`
	}
	return strings.Replace(page, "/* FONTS */", face(fontLatin, "U+0-FF, U+131, U+152-153, U+2BB-2BC, U+2C6, U+2DA, U+2DC, U+2000-206F, U+20AC, U+2122, U+2191, U+2193, U+2212")+
		face(fontMore, "U+100-130, U+132-151, U+154-2BA, U+1E00-1E9F, U+1EF2-1EFF, U+20A0-20AB, U+20AD-20C4"), 1)
})

// pageWindow is a window that shows one view of the page. Used on the main thread.
type pageWindow struct {
	view   string
	handle uintptr
	web    *edge.Chromium
	// width of the content, before the screen's scale; height follows what the page needs, or the window can be resized.
	width, height int
	resizable     bool
	quiet         bool // comes up without taking the keyboard, above other windows
	corner        bool // comes up at the end of the taskbar and not in the middle
	card          bool // only what the page draws, at the top of the screen: no title bar, and one can see through the rest
	ready, shown  bool
	state         func() any
	last          string
	onMessage     func(m pageMessage)
	onClose       func()
}

type pageMessage struct {
	Do     string `json:"do"`
	Height int    `json:"height"`
	Name   string `json:"name"`
	ID     string `json:"id"`
	On     bool   `json:"on"`
	files  []string
}

// tryOut is only ever set when building, to try out the windows: a port for looking into their pages. Phones nearby are left alone then.
var tryOut string

var pageWindows = map[uintptr]*pageWindow{}

// dataFolder is Relay's own, for settings and what the browser component keeps.
var dataFolder string

type rect struct{ left, top, right, bottom int32 }

func (w *pageWindow) style() (style, more uintptr) {
	const caption, systemMenu, minimizeBox, maximizeBox, thickFrame, topmost, clipChildren = 0x00C00000, 0x00080000, 0x00020000, 0x00010000, 0x00040000, 0x00000008, 0x02000000
	if w.card {
		const popup, noTaskbarButton, neverActive = 0x80000000, 0x00000080, 0x08000000
		return popup | clipChildren, topmost | noTaskbarButton | neverActive
	}
	style = caption | systemMenu | clipChildren
	if !w.quiet {
		style |= minimizeBox
	}
	if w.resizable {
		style |= thickFrame | maximizeBox
	}
	if w.quiet {
		more = topmost
	}
	return style, more
}

// open makes the window. It shows once the page has drawn itself, so that it never flashes empty. False if that can't work here.
func (w *pageWindow) open(title string) bool {
	if v, err := webviewloader.GetAvailableCoreWebView2BrowserVersionString(""); err != nil || v == "" {
		note("WebView2 is missing: %v", err)
		return false
	}
	if w.height == 0 {
		w.height = 240
	}
	style, more := w.style()
	instance, _, _ := getModuleHandle.Call(0)
	area, dpi := w.workArea()
	class := windowClass
	if w.card {
		class = cardClass
	}
	h, _, err := createWindow.Call(more, uintptr(unsafe.Pointer(text16(class))), uintptr(unsafe.Pointer(text16(title))), style, uintptr(area.left), uintptr(area.top), 100, 100, 0, 0, instance, 0)
	if h == 0 {
		note("no window: %v", err)
		return false
	}
	w.handle = h
	pageWindows[h] = w
	if w.card {
		seeThrough(h)
	}
	w.darken()
	w.place(area, dpi)

	c := edge.NewChromium()
	c.DataPath = filepath.Join(dataFolder, "WebView2")
	c.AdditionalBrowserArgs = []string{"--disable-background-networking", "--no-first-run"}
	if tryOut != "" {
		c.AdditionalBrowserArgs = append(c.AdditionalBrowserArgs, "--remote-debugging-port="+tryOut)
	}
	c.SetErrorCallback(browserFailed)
	c.MessageCallback = func(s string, _ *edge.ICoreWebView2, _ *edge.ICoreWebView2WebMessageReceivedEventArgs) {
		w.heard(s, nil)
	}
	c.MessageWithAdditionalObjectsCallback = func(s string, _ *edge.ICoreWebView2, args *edge.ICoreWebView2WebMessageReceivedEventArgs) {
		w.heard(s, droppedFiles(args))
	}
	c.ProcessFailedCallback = func(*edge.ICoreWebView2, *edge.ICoreWebView2ProcessFailedEventArgs) {
		note("a window's page has stopped working")
		onMain(w.close)
	}
	// Nothing else happens until it is there, because this waits for messages itself.
	holdQueue(true)
	ok := embed(c, h)
	holdQueue(false)
	if !ok {
		delete(pageWindows, h)
		destroyWindow.Call(h)
		w.handle = 0
		return false
	}
	w.web = c
	if s, err := c.GetSettings(); err == nil {
		s.PutAreDefaultContextMenusEnabled(false)
		s.PutAreDevToolsEnabled(false)
		s.PutIsStatusBarEnabled(false)
		s.PutIsZoomControlEnabled(false)
		s.PutAreDefaultScriptDialogsEnabled(false)
		s.PutIsBuiltInErrorPageEnabled(false)
		c.PutIsGeneralAutofillEnabled(false)
		c.PutIsPasswordAutosaveEnabled(false)
		c.PutIsSwipeNavigationEnabled(false)
		if s3 := s.GetICoreWebView2Settings3(); s3 != nil {
			s3.PutAreBrowserAcceleratorKeysEnabled(false)
		}
	}
	if c3 := c.GetController().GetICoreWebView2Controller3(); c3 != nil {
		c3.PutShouldDetectMonitorScaleChanges(true)
	}
	w.paint()
	c.Resize()
	c.NavigateToString(pageWithFonts())
	// If the page never says how tall it is, something is better than nothing.
	after(4*time.Second, w.show)
	return true
}

// paint gives the page's empty parts their colour.
func (w *pageWindow) paint() {
	if w.web == nil {
		return
	}
	r, g, b := ground()
	if w.card {
		w.web.SetBackgroundColour(0, 0, 0, 0)
	} else {
		w.web.SetBackgroundColour(r, g, b, 255)
	}
}

// seeThrough lets Windows respect how transparent each point of a window is. Asked to blur nothing, it does just that.
func seeThrough(h uintptr) {
	const enable, region = 0x1, 0x2
	minusOne := ^uintptr(0)
	nothing, _, _ := createRegion.Call(0, 0, minusOne, minusOne)
	b := struct {
		flags, on uint32
		region    uintptr
		maximized uint32
	}{enable | region, 1, nothing, 0}
	blurBehind.Call(h, uintptr(unsafe.Pointer(&b)))
	deleteObject.Call(nothing)
}

// embed puts the browser component into a window. The library stops the program for some errors, and panics after others.
func embed(c *edge.Chromium, h uintptr) (ok bool) {
	defer func() {
		if p := recover(); p != nil {
			note("no page for a window: %v", p)
			ok = false
		}
	}()
	return c.Embed(h) && c.GetController() != nil
}

func droppedFiles(args *edge.ICoreWebView2WebMessageReceivedEventArgs) []string {
	all, err := args.GetAdditionalObjects()
	if err != nil || all == nil {
		return nil
	}
	defer all.Release()
	n, _ := all.GetCount()
	fileID := windows.GUID{Data1: 0xf2c19559, Data2: 0x6bc1, Data3: 0x4583, Data4: [8]byte{0xa7, 0x57, 0x90, 0x02, 0x1b, 0xe9, 0xaf, 0xec}}
	var files []string
	for i := range n {
		o, err := all.GetValueAtIndex(i)
		if err != nil || o == nil {
			continue
		}
		var f *edge.ICoreWebView2File
		if comCall(unsafe.Pointer(o), 0, uintptr(unsafe.Pointer(&fileID)), uintptr(unsafe.Pointer(&f))) == 0 && f != nil {
			if path, err := f.GetPath(); err == nil && path != "" {
				files = append(files, path)
			}
			f.Release()
		}
		comCall(unsafe.Pointer(o), 2)
	}
	return files
}

// heard: the page says something. It is dealt with later, because the window may have to go because of it.
func (w *pageWindow) heard(s string, files []string) {
	var m pageMessage
	if json.Unmarshal([]byte(s), &m) != nil {
		return
	}
	m.files = files
	onMain(func() {
		switch {
		case w.handle == 0:
		case m.Do == "ready":
			w.ready = true
			w.refresh()
			w.onMessage(m)
		case m.Do == "height":
			if !w.resizable && m.Height > 0 && m.Height < 3000 {
				w.height = m.Height
				area, dpi := w.workArea()
				w.place(area, dpi)
			}
			w.show()
		case m.Do == "close":
			w.close()
		default:
			w.onMessage(m)
		}
	})
}

// refresh draws the page again if there is something new to show.
func (w *pageWindow) refresh() {
	if !w.ready || w.handle == 0 {
		return
	}
	b, err := json.Marshal(w.state())
	if err != nil || string(b) == w.last {
		return
	}
	w.last = string(b)
	w.run(`render("` + w.view + `",` + w.last + `)`)
}

func (w *pageWindow) run(script string) {
	if w.web != nil && w.handle != 0 {
		w.web.Eval(script)
	}
}

func (w *pageWindow) close() {
	h := w.handle
	if h == 0 {
		return
	}
	w.handle = 0
	delete(pageWindows, h)
	if w.web != nil {
		w.web.ShuttingDown()
		if c := w.web.GetController(); c != nil {
			const closeController = 24
			comCall(unsafe.Pointer(c), closeController)
		}
	}
	destroyWindow.Call(h)
	w.onClose()
}

type monitorInfo struct {
	size       uint32
	all, work  rect
	properties uint32
}

// workArea is the screen that the window is or will be on, without the taskbar, and its scale.
func (w *pageWindow) workArea() (rect, int) {
	var m uintptr
	const nearest = 2
	if w.shown {
		m, _, _ = monitorFromWindow.Call(w.handle, nearest)
	} else {
		var p point
		getCursorPos.Call(uintptr(unsafe.Pointer(&p)))
		m, _, _ = monitorFromPoint.Call(uintptr(uint32(p.x))|uintptr(uint32(p.y))<<32, nearest)
	}
	i := monitorInfo{}
	i.size = uint32(unsafe.Sizeof(i))
	getMonitorInfo.Call(m, uintptr(unsafe.Pointer(&i)))
	x, y := uint32(96), uint32(96)
	dpiForMonitor.Call(m, 0, uintptr(unsafe.Pointer(&x)), uintptr(unsafe.Pointer(&y)))
	return i.work, int(x)
}

// place gives the window its size, and its place if it isn't shown yet. One that grows stays on the screen.
func (w *pageWindow) place(area rect, dpi int) {
	letters := textScale()
	px := func(n int) int32 { return int32(math.Round(float64(n*dpi*letters) / 9600)) }
	style, more := w.style()
	r := rect{right: px(w.width), bottom: px(w.height)}
	adjustRectForDPI.Call(uintptr(unsafe.Pointer(&r)), style, 0, more, uintptr(dpi))
	width, height := min(r.right-r.left, area.right-area.left), min(r.bottom-r.top, area.bottom-area.top)
	x, y := area.left+(area.right-area.left-width)/2, area.top+(area.bottom-area.top)/5
	if w.shown {
		if zoomed, _, _ := isIconic.Call(w.handle); zoomed != 0 {
			return
		}
		var now rect
		getWindowRect.Call(w.handle, uintptr(unsafe.Pointer(&now)))
		x, y = now.left, now.top
		if w.corner && now.bottom > area.bottom-px(80) {
			y = now.bottom - height
		}
		x = max(area.left, min(x, area.right-width))
	} else if w.corner {
		x, y = area.right-width-px(12), area.bottom-height-px(12)
		// Next to the windows that are there already, if there is room.
		for _, o := range openWindows() {
			var r rect
			if o == w || !o.shown || o.card {
				continue
			}
			getWindowRect.Call(o.handle, uintptr(unsafe.Pointer(&r)))
			if left := r.left - px(12) - width; r.right > x && r.left < x+width && r.bottom > y && r.top < y+height && left >= area.left {
				x = left
			}
		}
	} else if w.card {
		y = area.top
	}
	y = max(area.top, min(y, area.bottom-height))
	const noZOrder, noActivate = 0x4, 0x10
	setWindowPos.Call(w.handle, 0, uintptr(x), uintptr(y), uintptr(width), uintptr(height), noZOrder|noActivate)
}

func (w *pageWindow) show() {
	if w.shown || w.handle == 0 {
		return
	}
	w.shown = true
	const normal, withoutActivating = 1, 4
	how := uintptr(normal)
	if w.quiet {
		how = withoutActivating
	}
	showWindow.Call(w.handle, how)
	if w.web != nil {
		// It was made in a hidden window and doesn't notice by itself that this has changed.
		w.web.Hide()
		w.web.Show()
	}
	if !w.quiet {
		w.toFront()
	}
}

func (w *pageWindow) toFront() {
	if w.handle == 0 || !w.shown {
		return
	}
	const restore = 9
	if r, _, _ := isIconic.Call(w.handle); r != 0 {
		showWindow.Call(w.handle, restore)
	}
	setForeground.Call(w.handle)
	w.focus()
}

// focus gives the keyboard to the page. The library's own way would end the program if that is not possible just now.
func (w *pageWindow) focus() {
	if w.web != nil && w.handle != 0 && w.shown {
		if c := w.web.GetController(); c != nil {
			c.MoveFocus(edge.COREWEBVIEW2_MOVE_FOCUS_REASON_PROGRAMMATIC)
		}
	}
}

func (w *pageWindow) pointed() bool {
	var p point
	var r rect
	getCursorPos.Call(uintptr(unsafe.Pointer(&p)))
	getWindowRect.Call(w.handle, uintptr(unsafe.Pointer(&r)))
	return p.x >= r.left && p.x < r.right && p.y >= r.top && p.y < r.bottom
}

// darken gives the title bar the colour of the page.
func (w *pageWindow) darken() {
	const immersiveDark, captionColour = 20, 35
	dark := uint32(0)
	if darkApps() {
		dark = 1
	}
	setWindowAttribute.Call(w.handle, immersiveDark, uintptr(unsafe.Pointer(&dark)), 4)
	r, g, b := ground()
	colour := uint32(r) | uint32(g)<<8 | uint32(b)<<16
	setWindowAttribute.Call(w.handle, captionColour, uintptr(unsafe.Pointer(&colour)), 4) // not before Windows 11
}

func pageWindowProc(h uintptr, id uint32, wp, lp uintptr) uintptr {
	w := pageWindows[h]
	if w != nil {
		switch id {
		case wmSize:
			if w.web != nil && wp != 1 {
				w.web.Resize()
			}
		case wmMove:
			if w.web != nil {
				w.web.NotifyParentWindowPositionChanged()
			}
		case wmActivate:
			if w.web != nil && wp&0xffff != 0 && wp>>16 == 0 {
				onMain(func() {
					if w.handle != 0 {
						w.focus()
					}
				})
			}
		case wmDPIChanged:
			r := **(**rect)(unsafe.Pointer(&lp))
			const noZOrder, noActivate = 0x4, 0x10
			setWindowPos.Call(h, 0, uintptr(r.left), uintptr(r.top), uintptr(r.right-r.left), uintptr(r.bottom-r.top), noZOrder|noActivate)
			return 0
		case wmSettingChange:
			onMain(func() {
				if w.handle != 0 {
					w.darken()
					if !w.resizable {
						area, dpi := w.workArea()
						w.place(area, dpi)
					}
					w.paint()
				}
			})
		case wmClose:
			onMain(w.close)
			return 0
		}
	}
	r, _, _ := defWindowProc.Call(h, uintptr(id), wp, lp)
	return r
}

// alert shows a problem in a box of its own, without stopping anything else.
func alert(text string) {
	go func() {
		runtime.LockOSThread()
		const information, foreground, topmost = 0x40, 0x10000, 0x40000
		windows.MessageBox(0, text16(text), text16("Relay"), information|foreground|topmost)
	}()
}

func openWindows() []*pageWindow {
	var all []*pageWindow
	for _, w := range pageWindows {
		all = append(all, w)
	}
	slices.SortFunc(all, func(a, b *pageWindow) int { return int(a.handle) - int(b.handle) })
	return all
}
