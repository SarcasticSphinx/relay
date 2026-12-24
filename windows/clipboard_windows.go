package main

import (
	"encoding/binary"
	"image"
	"strings"
	"time"
	"unicode/utf16"
	"unsafe"

	"golang.org/x/sys/windows"
)

var (
	user32            = windows.NewLazySystemDLL("user32.dll")
	openClipboard     = user32.NewProc("OpenClipboard")
	closeClipboard    = user32.NewProc("CloseClipboard")
	emptyClipboard    = user32.NewProc("EmptyClipboard")
	getClipboardData  = user32.NewProc("GetClipboardData")
	setClipboardData  = user32.NewProc("SetClipboardData")
	hasFormat         = user32.NewProc("IsClipboardFormatAvailable")
	registerFormat    = user32.NewProc("RegisterClipboardFormatW")
	clipboardNumber   = user32.NewProc("GetClipboardSequenceNumber")
	addFormatListener = user32.NewProc("AddClipboardFormatListener")
	globalAlloc       = kernel32.NewProc("GlobalAlloc")
	globalFree        = kernel32.NewProc("GlobalFree")
	globalLock        = kernel32.NewProc("GlobalLock")
	globalUnlock      = kernel32.NewProc("GlobalUnlock")
	globalSize        = kernel32.NewProc("GlobalSize")
	copyMemory        = kernel32.NewProc("RtlMoveMemory")
)

const formatDIB, formatText, formatFiles = 8, 13, 15

// clipboard watches Windows's clipboard and writes to it. Used on the main thread, whose window hears about changes.
type clipboard struct {
	onCopy func(text string)
	// onPicture gets a copied picture, already made smaller.
	onPicture func([]byte)
	// pictures: whether copied pictures are of interest at all.
	pictures func() bool
	enabled  bool

	window uintptr
	// seen is Windows's number of the newest copy that is known.
	seen                                               uint32
	formatPNG, excluded, ignored, notKept, notUploaded uintptr
}

func newClipboard(window uintptr) *clipboard {
	named := func(s string) uintptr {
		id, _, _ := registerFormat.Call(uintptr(unsafe.Pointer(text16(s))))
		return id
	}
	c := &clipboard{onCopy: func(string) {}, onPicture: func([]byte) {}, pictures: func() bool { return false }, window: window,
		formatPNG: named("PNG"),
		// Password managers and similar apps put these on copies that should not be shared or stored.
		excluded: named("ExcludeClipboardContentFromMonitorProcessing"), ignored: named("Clipboard Viewer Ignore"),
		notKept: named("CanIncludeInClipboardHistory"), notUploaded: named("CanUploadToCloudClipboard")}
	c.seen = c.number()
	addFormatListener.Call(window)
	return c
}

// enable starts with the next copy, not with what is there already.
func (c *clipboard) enable(on bool) {
	if on != c.enabled {
		c.enabled, c.seen = on, c.number()
	}
}

func (c *clipboard) number() uint32 {
	n, _, _ := clipboardNumber.Call()
	return uint32(n)
}

func has(format uintptr) bool {
	r, _, _ := hasFormat.Call(format)
	return r != 0
}

// open: another app may have the clipboard open for a moment.
func (c *clipboard) open(tries int, then func(), never func()) {
	if r, _, _ := openClipboard.Call(c.window); r != 0 {
		then()
		return
	}
	if tries == 0 {
		note("another app keeps the clipboard open")
		never()
		return
	}
	after(25*time.Millisecond, func() { c.open(tries-1, then, never) })
}

// changed: Windows says that something was copied.
func (c *clipboard) changed() {
	if !c.enabled || c.number() == c.seen {
		return
	}
	c.open(40, func() {
		number := c.number()
		if number == c.seen {
			closeClipboard.Call()
			return
		}
		c.seen = number
		text, picture, isPNG := c.read()
		closeClipboard.Call()
		switch {
		case text != "":
			c.onCopy(text)
		case picture != nil:
			go func() {
				var p image.Image
				var err error
				if isPNG {
					p, err = openPicture(picture)
				} else {
					p, err = fromDIB(picture)
				}
				if err != nil {
					note("a copied picture can't be read: %v", err)
					return
				}
				if small := shrink(p); small != nil {
					onMain(func() {
						if c.seen == number {
							c.onPicture(small)
						}
					})
				}
			}()
		}
	}, func() {})
}

func (c *clipboard) read() (text string, picture []byte, isPNG bool) {
	private := func(f uintptr) bool {
		b := getData(f, 4)
		return len(b) == 4 && binary.LittleEndian.Uint32(b) == 0
	}
	if has(c.excluded) || has(c.ignored) || private(c.notKept) || private(c.notUploaded) {
		return "", nil, false
	}
	if has(formatText) {
		b := getData(formatText, 4*maxText)
		u := make([]uint16, 0, len(b)/2)
		for i := 0; i+1 < len(b); i += 2 {
			v := binary.LittleEndian.Uint16(b[i:])
			if v == 0 {
				break
			}
			u = append(u, v)
		}
		// Other systems end lines with one character, not two.
		return strings.ReplaceAll(string(utf16.Decode(u)), "\r\n", "\n"), nil, false
	}
	if !c.pictures() || has(formatFiles) {
		return "", nil, false
	}
	if has(c.formatPNG) {
		if b := getData(c.formatPNG, 200<<20); b != nil {
			return "", b, true
		}
	}
	return "", getData(formatDIB, 4*maxOpened+1024), false
}

// getData copies from the open clipboard. Nil if there is nothing, or more than that.
func getData(format uintptr, most int) []byte {
	if !has(format) {
		return nil
	}
	h, _, _ := getClipboardData.Call(format)
	if h == 0 {
		return nil
	}
	n, _, _ := globalSize.Call(h)
	if n == 0 || int(n) > most {
		if format != formatText {
			return nil
		}
		note("copied text of %d KB is too long", n>>11)
		return nil
	}
	p, _, _ := globalLock.Call(h)
	if p == 0 {
		return nil
	}
	defer globalUnlock.Call(h)
	b := make([]byte, n)
	copyMemory.Call(uintptr(unsafe.Pointer(&b[0])), p, n)
	return b
}

func setData(format uintptr, b []byte) bool {
	const movable = 0x0002
	h, _, _ := globalAlloc.Call(movable, uintptr(max(1, len(b))))
	if h == 0 {
		return false
	}
	p, _, _ := globalLock.Call(h)
	if p == 0 {
		globalFree.Call(h)
		return false
	}
	if len(b) > 0 {
		copyMemory.Call(p, uintptr(unsafe.Pointer(&b[0])), uintptr(len(b)))
	}
	globalUnlock.Call(h)
	if r, _, _ := setClipboardData.Call(format, h); r == 0 {
		globalFree.Call(h)
		return false
	}
	return true // it belongs to Windows now
}

type clipData struct {
	format uintptr
	data   []byte
}

func (c *clipboard) put(all []clipData) {
	c.open(40, func() {
		emptyClipboard.Call()
		for _, d := range all {
			if !setData(d.format, d.data) {
				note("the clipboard didn't take something")
			}
		}
		closeClipboard.Call()
		c.seen = c.number()
	}, func() {})
}

// write puts text on the clipboard. Windows and similar apps don't keep a secret one in the clipboard's history.
func (c *clipboard) write(s string, secret bool) {
	s = strings.ReplaceAll(strings.ReplaceAll(strings.ReplaceAll(s, "\x00", ""), "\r\n", "\n"), "\n", "\r\n")
	b := make([]byte, 0, 2*len(s)+2)
	for _, v := range utf16.Encode([]rune(s)) {
		b = binary.LittleEndian.AppendUint16(b, v)
	}
	all := []clipData{{formatText, append(b, 0, 0)}}
	if secret {
		no := make([]byte, 4)
		all = append(all, clipData{c.excluded, no}, clipData{c.notKept, no}, clipData{c.notUploaded, no})
	}
	c.put(all)
}

// writePicture puts a picture from the phone on the clipboard, unless something newer was copied meanwhile.
func (c *clipboard) writePicture(picture []byte) {
	before := c.number()
	go func() {
		asPNG, asDIB, err := expand(picture)
		if err != nil {
			note("the phone's picture can't be read: %v", err)
			return
		}
		onMain(func() {
			if c.number() == before {
				c.put([]clipData{{c.formatPNG, asPNG}, {formatDIB, asDIB}})
			}
		})
	}()
}
