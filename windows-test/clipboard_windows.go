package main

import (
	"errors"
	"runtime"
	"strings"
	"time"
	"unicode/utf16"
	"unsafe"

	"golang.org/x/sys/windows"
)

var (
	user32           = windows.NewLazySystemDLL("user32.dll")
	kernel32         = windows.NewLazySystemDLL("kernel32.dll")
	openClipboard    = user32.NewProc("OpenClipboard")
	closeClipboard   = user32.NewProc("CloseClipboard")
	emptyClipboard   = user32.NewProc("EmptyClipboard")
	getClipboardData = user32.NewProc("GetClipboardData")
	setClipboardData = user32.NewProc("SetClipboardData")
	hasFormat        = user32.NewProc("IsClipboardFormatAvailable")
	globalAlloc      = kernel32.NewProc("GlobalAlloc")
	globalFree       = kernel32.NewProc("GlobalFree")
	globalLock       = kernel32.NewProc("GlobalLock")
	globalUnlock     = kernel32.NewProc("GlobalUnlock")
	globalSize       = kernel32.NewProc("GlobalSize")
	moveMemory       = kernel32.NewProc("RtlMoveMemory")
)

const (
	unicodeText = 13
	moveable    = 2
)

// withClipboard waits a moment if another program has the clipboard open.
func withClipboard(f func() error) error {
	runtime.LockOSThread()
	defer runtime.UnlockOSThread()
	for i := 0; ; i++ {
		if ok, _, err := openClipboard.Call(0); ok != 0 {
			break
		} else if i == 20 {
			return err
		}
		time.Sleep(50 * time.Millisecond)
	}
	defer closeClipboard.Call()
	return f()
}

// clipboard returns the text on it, or nothing if it holds something else.
func clipboard() (text string, err error) {
	if ok, _, _ := hasFormat.Call(unicodeText); ok == 0 {
		return "", nil
	}
	err = withClipboard(func() error {
		h, _, err := getClipboardData.Call(unicodeText)
		if h == 0 {
			return err
		}
		size, _, _ := globalSize.Call(h)
		if size < 2 {
			return nil
		}
		p, _, err := globalLock.Call(h)
		if p == 0 {
			return err
		}
		defer globalUnlock.Call(h)
		b := make([]uint16, size/2)
		moveMemory.Call(uintptr(unsafe.Pointer(&b[0])), p, uintptr(len(b)*2))
		text = windows.UTF16ToString(b)
		return nil
	})
	return text, err
}

func setClipboard(text string) error {
	text = strings.ReplaceAll(strings.ReplaceAll(text, "\r\n", "\n"), "\n", "\r\n")
	b := append(utf16.Encode([]rune(text)), 0)
	return withClipboard(func() error {
		h, _, err := globalAlloc.Call(moveable, uintptr(len(b)*2))
		if h == 0 {
			return err
		}
		p, _, err := globalLock.Call(h)
		if p == 0 {
			globalFree.Call(h)
			return err
		}
		moveMemory.Call(p, uintptr(unsafe.Pointer(&b[0])), uintptr(len(b)*2))
		globalUnlock.Call(h)
		emptyClipboard.Call()
		if ok, _, err := setClipboardData.Call(unicodeText, h); ok == 0 {
			globalFree.Call(h)
			return errors.Join(errors.New("SetClipboardData"), err)
		}
		return nil // the memory is Windows's now
	})
}
