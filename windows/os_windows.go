package main

import (
	"errors"
	"net"
	"os"
	"runtime"
	"slices"
	"strings"
	"time"
	"unsafe"

	"golang.org/x/sys/windows"
)

func init() {
	if path, err := windows.KnownFolderPath(windows.FOLDERID_Downloads, 0); err == nil {
		downloads = func() string { return path }
	}
	keepAwake = func() func() {
		stop := make(chan struct{})
		go stayAwake(stop)
		return func() { close(stop) }
	}
}

func screenshotFolder() string {
	path, err := windows.KnownFolderPath(windows.FOLDERID_Screenshots, windows.KF_FLAG_CREATE)
	if err != nil {
		note("no folder for screenshots: %v", err)
	}
	return path
}

// waitForChange returns when files come or go in the folder, or after that time. False if it can't be watched, or was stopped.
func waitForChange(folder string, most time.Duration, stop chan struct{}) bool {
	h, err := windows.FindFirstChangeNotification(folder, false, windows.FILE_NOTIFY_CHANGE_FILE_NAME)
	if err != nil {
		return false
	}
	defer windows.FindCloseChangeNotification(h)
	stopped, err := windows.CreateEvent(nil, 1, 0, nil)
	if err != nil {
		return false
	}
	done, over := make(chan struct{}), make(chan struct{})
	go func() {
		defer close(over)
		select {
		case <-stop:
			windows.SetEvent(stopped)
		case <-done:
		}
	}()
	which, err := windows.WaitForMultipleObjects([]windows.Handle{stopped, h}, false, uint32(most.Milliseconds()))
	close(done)
	<-over
	windows.CloseHandle(stopped)
	return err == nil && which != windows.WAIT_OBJECT_0
}

func text16(s string) *uint16 {
	p, err := windows.UTF16PtrFromString(strings.ReplaceAll(s, "\x00", ""))
	if err != nil {
		panic(err)
	}
	return p
}

func freeSpace(folder string) (free uint64, err error) {
	err = windows.GetDiskFreeSpaceEx(text16(folder), &free, nil, nil)
	return free, err
}

func setHidden(path string, on bool) {
	p := text16(path)
	a, err := windows.GetFileAttributes(p)
	if err != nil {
		return
	}
	if a &^= windows.FILE_ATTRIBUTE_HIDDEN; on {
		a |= windows.FILE_ATTRIBUTE_HIDDEN
	}
	windows.SetFileAttributes(p, a)
}

// markForeign lets Windows warn before a program that came from another device is run.
func markForeign(path string) {
	os.WriteFile(path+":Zone.Identifier", []byte("[ZoneTransfer]\r\nZoneId=3\r\n"), 0o600)
}

// moveNew never replaces a file.
func moveNew(from, to string) error { return windows.MoveFileEx(text16(from), text16(to), 0) }

// protect encrypts so that only this Windows account can read it again.
func protect(b []byte) ([]byte, error) {
	return crypt(b, func(in, out *windows.DataBlob) error {
		return windows.CryptProtectData(in, nil, nil, 0, nil, windows.CRYPTPROTECT_UI_FORBIDDEN, out)
	})
}

func unprotect(b []byte) ([]byte, error) {
	return crypt(b, func(in, out *windows.DataBlob) error {
		return windows.CryptUnprotectData(in, nil, nil, 0, nil, windows.CRYPTPROTECT_UI_FORBIDDEN, out)
	})
}

func crypt(b []byte, how func(in, out *windows.DataBlob) error) ([]byte, error) {
	if len(b) == 0 {
		return nil, errors.New("nothing to protect")
	}
	var out windows.DataBlob
	if err := how(&windows.DataBlob{Size: uint32(len(b)), Data: &b[0]}, &out); err != nil {
		return nil, err
	}
	defer windows.LocalFree(windows.Handle(unsafe.Pointer(out.Data)))
	return slices.Clone(unsafe.Slice(out.Data, out.Size)), nil
}

// Names of adapters that no phone can reach this PC through.
var virtual = []string{"virtual", "vmware", "hyper-v", "vethernet", "vpn", "tap-", "wintun", "wireguard", "tailscale", "zerotier", "docker", "wsl", "loopback", "bluetooth"}

type adapter struct {
	name, address string
	index         uint32
	wifi, gateway bool
}

// adapters are this PC's own IPv4 addresses in networks where a phone could be.
func adapters() []adapter {
	size := uint32(16 << 10)
	var buffer []byte
	for {
		buffer = make([]byte, size)
		err := windows.GetAdaptersAddresses(windows.AF_INET, windows.GAA_FLAG_INCLUDE_GATEWAYS|windows.GAA_FLAG_SKIP_ANYCAST|windows.GAA_FLAG_SKIP_MULTICAST|windows.GAA_FLAG_SKIP_DNS_SERVER,
			0, (*windows.IpAdapterAddresses)(unsafe.Pointer(&buffer[0])), &size)
		if err == nil {
			break
		}
		if err != windows.ERROR_BUFFER_OVERFLOW {
			return nil
		}
	}
	var all []adapter
	for a := (*windows.IpAdapterAddresses)(unsafe.Pointer(&buffer[0])); a != nil; a = a.Next {
		if a.OperStatus != windows.IfOperStatusUp || a.IfType != windows.IF_TYPE_ETHERNET_CSMACD && a.IfType != windows.IF_TYPE_IEEE80211 {
			continue
		}
		about := strings.ToLower(windows.UTF16PtrToString(a.Description) + " " + windows.UTF16PtrToString(a.FriendlyName))
		// The phone's own network is on an adapter that Windows calls virtual, too, if it is Wi-Fi Direct.
		if slices.ContainsFunc(virtual, func(v string) bool { return strings.Contains(about, v) }) {
			continue
		}
		for u := a.FirstUnicastAddress; u != nil; u = u.Next {
			ip := u.Address.IP()
			if v4 := ip.To4(); v4 != nil && !v4.IsLinkLocalUnicast() && !v4.IsLoopback() {
				all = append(all, adapter{name: windows.UTF16PtrToString(a.FriendlyName), address: v4.String(), index: a.IfIndex,
					wifi: a.IfType == windows.IF_TYPE_IEEE80211, gateway: a.FirstGatewayAddress != nil})
			}
		}
	}
	// Those that lead somewhere come first.
	slices.SortStableFunc(all, func(a, b adapter) int {
		switch {
		case a.gateway == b.gateway:
			return 0
		case a.gateway:
			return -1
		}
		return 1
	})
	return all
}

func localAddresses() []string {
	var all []string
	for _, a := range adapters() {
		if net.ParseIP(a.address) != nil {
			all = append(all, a.address)
		}
	}
	return all
}

// computerName is the name from Windows's settings, in the spelling the user chose.
func computerName() string {
	n := uint32(256)
	b := make([]uint16, n)
	if windows.GetComputerNameEx(windows.ComputerNamePhysicalDnsHostname, &b[0], &n) == nil && n > 0 {
		return windows.UTF16ToString(b[:n])
	}
	if h, err := os.Hostname(); err == nil {
		return h
	}
	return "Windows PC"
}

var kernel32 = windows.NewLazySystemDLL("kernel32.dll")

var setThreadExecutionState = kernel32.NewProc("SetThreadExecutionState")

// stayAwake counts for as long as its thread lives, so it keeps one for itself.
func stayAwake(stop chan struct{}) {
	const continuous, system = 0x80000000, 0x00000001
	runtime.LockOSThread()
	defer runtime.UnlockOSThread()
	setThreadExecutionState.Call(continuous | system)
	<-stop
	setThreadExecutionState.Call(continuous)
}
