package main

import (
	"encoding/hex"
	"encoding/xml"
	"errors"
	"fmt"
	"runtime"
	"strings"
	"syscall"
	"time"
	"unsafe"

	"github.com/go-ole/go-ole"
	"golang.org/x/sys/windows"
)

var (
	wlanapi        = windows.NewLazySystemDLL("wlanapi.dll")
	wlanOpen       = wlanapi.NewProc("WlanOpenHandle")
	wlanClose      = wlanapi.NewProc("WlanCloseHandle")
	wlanInterfaces = wlanapi.NewProc("WlanEnumInterfaces")
	wlanConnect    = wlanapi.NewProc("WlanConnect")
	wlanDisconnect = wlanapi.NewProc("WlanDisconnect")
	wlanGetProfile = wlanapi.NewProc("WlanGetProfile")
	wlanQuery      = wlanapi.NewProc("WlanQueryInterface")
	wlanSet        = wlanapi.NewProc("WlanSetInterface")
	wlanFree       = wlanapi.NewProc("WlanFreeMemory")
)

// phoneNetwork is the phone's own Wi-Fi network, for when it shares no other with this PC. This PC joins it for files and then
// goes back to its usual one. Windows doesn't remember it. Used on the main thread.
type phoneNetwork struct {
	// name of the network this PC is in or on its way to
	name string
	// before is the network that this PC was in, turnedOn: Wi-Fi was off, and is turned off again afterwards.
	before   string
	turnedOn bool
	// work is done one after the other, on one other thread.
	work chan func()
}

func newPhoneNetwork() *phoneNetwork {
	n := &phoneNetwork{work: make(chan func(), 64)}
	go func() {
		for f := range n.work {
			f()
		}
	}()
	return n
}

func (n *phoneNetwork) joined() bool { return n.name != "" }

// phoneNetworkAddress: Android always uses the same range for networks of its own.
func phoneNetworkAddress() string {
	for _, a := range adapters() {
		if a.wifi && strings.HasPrefix(a.address, "192.168.49.") {
			return a.address
		}
	}
	return ""
}

func (n *phoneNetwork) join(name, password string, done func(bool)) {
	if !strings.HasPrefix(name, "DIRECT-") || len(name) > 32 || len(password) < 8 || len(password) > 63 {
		done(false)
		return
	}
	if n.name == name && phoneNetworkAddress() != "" {
		done(true)
		return
	}
	n.name = name
	n.work <- func() {
		started := time.Now()
		before, on, err := enterNetwork(name, password)
		if err != nil {
			note("the phone's network: %v", err)
		}
		note("the phone's network: joined %v after %v", err == nil, time.Since(started).Round(time.Millisecond))
		onMain(func() {
			if before != "" && !strings.HasPrefix(before, "DIRECT-") {
				n.before = before
			}
			n.turnedOn = n.turnedOn || on
			if err != nil {
				n.leave()
			}
			done(err == nil)
		})
	}
}

// leave goes back to the usual network.
func (n *phoneNetwork) leave() {
	if n.name == "" {
		return
	}
	before, off := n.before, n.turnedOn
	n.name, n.before, n.turnedOn = "", "", false
	n.work <- func() {
		if err := goBack(before, off); err != nil {
			note("back to the usual network: %v", err)
		}
	}
}

// leaveNow is for when Relay is about to quit.
func (n *phoneNetwork) leaveNow() {
	n.leave()
	over := make(chan struct{})
	n.work <- func() { close(over) }
	select {
	case <-over:
	case <-time.After(5 * time.Second):
	}
}

// wifi is Windows's Wi-Fi service, with the first adapter of this PC.
type wifi struct {
	handle  uintptr
	adapter windows.GUID
}

func openWifi() (*wifi, error) {
	if wlanOpen.Find() != nil {
		return nil, errors.New("this Windows has no Wi-Fi")
	}
	w, version := &wifi{}, uint32(0)
	if e, _, _ := wlanOpen.Call(2, 0, uintptr(unsafe.Pointer(&version)), uintptr(unsafe.Pointer(&w.handle))); e != 0 {
		return nil, fmt.Errorf("Wi-Fi isn't available: %w", windows.Errno(e))
	}
	type list struct {
		count, index uint32
		first        struct {
			id    windows.GUID
			about [256]uint16
			state uint32
		}
	}
	var all *list
	if e, _, _ := wlanInterfaces.Call(w.handle, 0, uintptr(unsafe.Pointer(&all))); e != 0 || all == nil {
		w.close()
		return nil, fmt.Errorf("no Wi-Fi adapter: %w", windows.Errno(e))
	}
	count := all.count
	if count > 0 {
		w.adapter = all.first.id
	}
	wlanFree.Call(uintptr(unsafe.Pointer(all)))
	if count == 0 {
		w.close()
		return nil, errors.New("no Wi-Fi adapter")
	}
	return w, nil
}

func (w *wifi) close() { wlanClose.Call(w.handle, 0) }

const radioState, radioIsOn, radioIsOff = 4, 1, 2

type radioPart struct{ index, software, hardware uint32 }

// radios says whether Wi-Fi is on, in each part of the adapter.
func (w *wifi) radios() []radioPart {
	type states struct {
		count uint32
		all   [64]radioPart
	}
	var size uint32
	var s *states
	if e, _, _ := wlanQuery.Call(w.handle, uintptr(unsafe.Pointer(&w.adapter)), radioState, 0, uintptr(unsafe.Pointer(&size)), uintptr(unsafe.Pointer(&s)), 0); e != 0 || s == nil {
		return nil
	}
	defer wlanFree.Call(uintptr(unsafe.Pointer(s)))
	return append([]radioPart(nil), s.all[:min(s.count, 64)]...)
}

func (w *wifi) turn(to uint32) {
	for _, r := range w.radios() {
		r.software = to
		wlanSet.Call(w.handle, uintptr(unsafe.Pointer(&w.adapter)), radioState, unsafe.Sizeof(r), uintptr(unsafe.Pointer(&r)), 0)
	}
}

type connectionParameters struct {
	mode    uint32
	profile *uint16
	ssid    uintptr
	allowed uintptr
	kind    uint32
	flags   uint32
}

func (w *wifi) connect(mode uint32, profile string) error {
	const infrastructure = 1
	p := connectionParameters{mode: mode, profile: text16(profile), kind: infrastructure}
	if e, _, _ := wlanConnect.Call(w.handle, uintptr(unsafe.Pointer(&w.adapter)), uintptr(unsafe.Pointer(&p)), 0); e != 0 {
		return windows.Errno(e)
	}
	runtime.KeepAlive(p)
	return nil
}

// networkProfile is what Windows wants to know about a network with a password.
func networkProfile(name, password string) string {
	safe := func(s string) string {
		var b strings.Builder
		xml.EscapeText(&b, []byte(s))
		return b.String()
	}
	return `<?xml version="1.0"?><WLANProfile xmlns="http://www.microsoft.com/networking/WLAN/profile/v1"><name>` + safe(name) + `</name><SSIDConfig><SSID><hex>` +
		strings.ToUpper(hex.EncodeToString([]byte(name))) + `</hex><name>` + safe(name) + `</name></SSID></SSIDConfig><connectionType>ESS</connectionType><connectionMode>manual</connectionMode>` +
		`<MSM><security><authEncryption><authentication>WPA2PSK</authentication><encryption>AES</encryption><useOneX>false</useOneX></authEncryption>` +
		`<sharedKey><keyType>passPhrase</keyType><protected>false</protected><keyMaterial>` + safe(password) + `</keyMaterial></sharedKey></security></MSM></WLANProfile>`
}

// enterNetwork returns the network this PC was in before, and whether Wi-Fi had to be turned on.
func enterNetwork(name, password string) (before string, on bool, err error) {
	w, err := openWifi()
	if err != nil {
		return "", false, err
	}
	defer w.close()
	for _, r := range w.radios() {
		if r.hardware == radioIsOff {
			return "", false, errors.New("Wi-Fi is turned off by a switch")
		}
		on = on || r.software == radioIsOff
	}
	if on {
		w.turn(radioIsOn)
		time.Sleep(time.Second)
	} else {
		before = w.current()
	}
	// A network that has just appeared may take more than one look.
	const temporary = 1
	profile := networkProfile(name, password)
	for end := time.Now().Add(20 * time.Second); time.Now().Before(end); {
		if err = w.connect(temporary, profile); err != nil {
			time.Sleep(time.Second)
			continue
		}
		for try := time.Now().Add(7 * time.Second); time.Now().Before(try); time.Sleep(100 * time.Millisecond) {
			if phoneNetworkAddress() != "" {
				return before, on, nil
			}
		}
	}
	if err == nil {
		err = errors.New("it can't be found")
	}
	return before, on, err
}

func goBack(before string, off bool) error {
	w, err := openWifi()
	if err != nil {
		return err
	}
	defer w.close()
	if off {
		w.turn(radioIsOff)
		return nil
	}
	const saved = 0
	if before != "" {
		return w.connect(saved, before)
	}
	if phoneNetworkAddress() != "" {
		// After this, Windows joins no network by itself until the user does. But there was none before either.
		wlanDisconnect.Call(w.handle, uintptr(unsafe.Pointer(&w.adapter)), 0)
	}
	return nil
}

// current is the saved network that this PC is in. Asking the Wi-Fi service for it would need the permission to know where the PC
// is, so this asks for the name of the connection instead, which is the same.
func (w *wifi) current() string {
	name := networkOf(w.adapter)
	if name == "" {
		return ""
	}
	var found *uint16
	flags := uint32(0)
	if e, _, _ := wlanGetProfile.Call(w.handle, uintptr(unsafe.Pointer(&w.adapter)), uintptr(unsafe.Pointer(text16(name))), 0, uintptr(unsafe.Pointer(&found)), uintptr(unsafe.Pointer(&flags)), 0); e != 0 {
		return ""
	}
	wlanFree.Call(uintptr(unsafe.Pointer(found)))
	return name
}

// comCall calls a function of a Windows object by its place in the object's list.
func comCall(object unsafe.Pointer, place int, args ...uintptr) uintptr {
	table := *(*unsafe.Pointer)(object)
	f := *(*uintptr)(unsafe.Add(table, uintptr(place)*unsafe.Sizeof(uintptr(0))))
	r, _, _ := syscall.SyscallN(f, append([]uintptr{uintptr(object)}, args...)...)
	return r
}

// networkOf is the name of the network that an adapter is in, from Windows's list of networks.
func networkOf(adapter windows.GUID) string {
	runtime.LockOSThread()
	defer runtime.UnlockOSThread()
	if ole.CoInitializeEx(0, ole.COINIT_MULTITHREADED) == nil {
		defer ole.CoUninitialize()
	}
	manager, err := ole.CreateInstance(ole.NewGUID("{DCB00C01-570F-4A9B-8D69-199FDBA5723B}"), ole.NewGUID("{DCB00000-570F-4A9B-8D69-199FDBA5723B}"))
	if err != nil {
		return ""
	}
	defer manager.Release()
	var all unsafe.Pointer
	const getConnections, next, getNetwork, getAdapter, getName = 9, 8, 7, 12, 7
	if comCall(unsafe.Pointer(manager), getConnections, uintptr(unsafe.Pointer(&all))) != 0 || all == nil {
		return ""
	}
	defer comCall(all, 2)
	for {
		var one unsafe.Pointer
		var got uint32
		if comCall(all, next, 1, uintptr(unsafe.Pointer(&one)), uintptr(unsafe.Pointer(&got))) != 0 || one == nil {
			return ""
		}
		var id windows.GUID
		var network unsafe.Pointer
		comCall(one, getAdapter, uintptr(unsafe.Pointer(&id)))
		if id == adapter {
			comCall(one, getNetwork, uintptr(unsafe.Pointer(&network)))
		}
		comCall(one, 2)
		if network != nil {
			var name *uint16
			comCall(network, getName, uintptr(unsafe.Pointer(&name)))
			comCall(network, 2)
			if name == nil {
				return ""
			}
			s := windows.UTF16PtrToString(name)
			ole.SysFreeString((*int16)(unsafe.Pointer(name)))
			return s
		}
	}
}
