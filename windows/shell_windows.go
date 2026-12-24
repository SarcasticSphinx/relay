package main

import (
	"bytes"
	"encoding/base64"
	"encoding/binary"
	"image"
	"image/png"
	"os"
	"os/exec"
	"path/filepath"
	"runtime"
	"slices"
	"strings"
	"syscall"
	"unsafe"

	"github.com/go-ole/go-ole"
	"golang.org/x/sys/windows"
	"golang.org/x/sys/windows/registry"
)

// What Relay has to do with the rest of Windows: starting with it, its firewall, Explorer and its pictures of files.

const (
	runKey      = `Software\Microsoft\Windows\CurrentVersion\Run`
	approvedKey = `Software\Microsoft\Windows\CurrentVersion\Explorer\StartupApproved\Run`
	runName     = "Relay"
)

// ownPath is written out in full, because Windows also starts programs by short names like RELAY~1.EXE.
func ownPath() string {
	p, err := os.Executable()
	if err != nil {
		return ""
	}
	b := make([]uint16, windows.MAX_LONG_PATH)
	if n, err := windows.GetLongPathName(text16(p), &b[0], uint32(len(b))); err == nil && n > 0 && int(n) < len(b) {
		return windows.UTF16ToString(b[:n])
	}
	return p
}

// opensAtLogin also knows whether the user has turned Relay off in Windows's own list of apps that start.
func opensAtLogin() bool {
	k, err := registry.OpenKey(registry.CURRENT_USER, runKey, registry.QUERY_VALUE)
	if err != nil {
		return false
	}
	defer k.Close()
	if v, _, err := k.GetStringValue(runName); err != nil || !strings.Contains(strings.ToLower(v), strings.ToLower(ownPath())) {
		return false
	}
	return !turnedOffByUser()
}

func turnedOffByUser() bool {
	k, err := registry.OpenKey(registry.CURRENT_USER, approvedKey, registry.QUERY_VALUE)
	if err != nil {
		return false
	}
	defer k.Close()
	b, _, err := k.GetBinaryValue(runName)
	return err == nil && len(b) > 0 && b[0]&1 == 1
}

func setOpensAtLogin(on bool) {
	k, _, err := registry.CreateKey(registry.CURRENT_USER, runKey, registry.SET_VALUE)
	if err != nil {
		note("can't change what opens at login: %v", err)
		return
	}
	defer k.Close()
	if !on {
		k.DeleteValue(runName)
		return
	}
	k.SetStringValue(runName, `"`+ownPath()+`" --quiet`)
	if a, err := registry.OpenKey(registry.CURRENT_USER, approvedKey, registry.SET_VALUE); err == nil {
		a.DeleteValue(runName)
		a.Close()
	}
}

const firewallKey = `SYSTEM\CurrentControlSet\Services\SharedAccess\Parameters\FirewallPolicy`

// firewallBlocks tells whether Windows's firewall keeps phones from connecting to this PC, in one of the networks it is in now.
func firewallBlocks() bool {
	k, err := registry.OpenKey(registry.LOCAL_MACHINE, firewallKey+`\FirewallRules`, registry.QUERY_VALUE)
	if err != nil {
		return false // another firewall, or none
	}
	defer k.Close()
	names, _ := k.ReadValueNames(0)
	var rules []string
	for _, n := range names {
		if v, _, err := k.GetStringValue(n); err == nil {
			rules = append(rules, v)
		}
	}
	for _, network := range networkKinds() {
		if firewallOn(network) && !allowed(rules, ownPath(), network) {
			return true
		}
	}
	return false
}

func firewallOn(network string) bool {
	name := map[string]string{"Public": "PublicProfile", "Private": "StandardProfile", "Domain": "DomainProfile"}[network]
	k, err := registry.OpenKey(registry.LOCAL_MACHINE, firewallKey+`\`+name, registry.QUERY_VALUE)
	if err != nil {
		return false
	}
	defer k.Close()
	on, _, err := k.GetIntegerValue("EnableFirewall")
	return err == nil && on == 1
}

// allowed: a rule lets others connect to the program in this kind of network, and none forbids it.
func allowed(rules []string, program, network string) bool {
	yes := false
	for _, r := range rules {
		is := map[string][]string{}
		for _, part := range strings.Split(r, "|") {
			if name, v, ok := strings.Cut(part, "="); ok {
				is[name] = append(is[name], v)
			}
		}
		one := func(name string) string {
			if len(is[name]) == 0 {
				return ""
			}
			return is[name][0]
		}
		if one("Active") != "TRUE" || one("Dir") != "In" || !strings.EqualFold(expanded(one("App")), program) {
			continue
		}
		if p := one("Protocol"); p != "" && p != "6" || len(is["Profile"]) > 0 && !slices.Contains(is["Profile"], network) {
			continue
		}
		if one("Action") == "Block" {
			return false
		}
		yes = yes || one("Action") == "Allow" && one("LPort") == ""
	}
	return yes
}

func expanded(path string) string {
	if s, err := registry.ExpandString(path); err == nil {
		return s
	}
	return path
}

// askForFirewall lets Windows ask the user whether Relay may change the firewall. A Relay of its own does that and ends.
func askForFirewall(done func()) {
	go func() {
		const hidden = 0
		if err := windows.ShellExecute(0, text16("runas"), text16(ownPath()), text16("--allow-firewall"), nil, hidden); err != nil {
			note("the firewall stays as it is: %v", err)
		}
		onMain(done)
	}()
}

// allowInFirewall needs an administrator. An earlier “no” to Windows's question is a rule, too, and would win.
func allowInFirewall() error {
	run := func(args ...string) error {
		c := exec.Command(filepath.Join(os.Getenv("SystemRoot"), "System32", "netsh.exe"), append([]string{"advfirewall", "firewall"}, args...)...)
		c.SysProcAttr = &syscall.SysProcAttr{HideWindow: true}
		return c.Run()
	}
	run("delete", "rule", "name=all", "dir=in", "program="+ownPath())
	return run("add", "rule", "name=Relay", "dir=in", "action=allow", "program="+ownPath(), "protocol=TCP", "profile=any", "enable=yes")
}

// networkKinds are what Windows takes the networks for that this PC is in.
func networkKinds() []string {
	runtime.LockOSThread()
	defer runtime.UnlockOSThread()
	if ole.CoInitializeEx(0, ole.COINIT_MULTITHREADED) == nil {
		defer ole.CoUninitialize()
	}
	manager, err := ole.CreateInstance(ole.NewGUID("{DCB00C01-570F-4A9B-8D69-199FDBA5723B}"), ole.NewGUID("{DCB00000-570F-4A9B-8D69-199FDBA5723B}"))
	if err != nil {
		return nil
	}
	defer manager.Release()
	const getNetworks, connected, next, getCategory = 7, 1, 8, 18
	var all unsafe.Pointer
	if comCall(unsafe.Pointer(manager), getNetworks, connected, uintptr(unsafe.Pointer(&all))) != 0 || all == nil {
		return nil
	}
	defer comCall(all, 2)
	var kinds []string
	for {
		var one unsafe.Pointer
		var got, kind uint32
		if comCall(all, next, 1, uintptr(unsafe.Pointer(&one)), uintptr(unsafe.Pointer(&got))) != 0 || one == nil {
			return kinds
		}
		if comCall(one, getCategory, uintptr(unsafe.Pointer(&kind))) == 0 && kind < 3 {
			if k := []string{"Public", "Private", "Domain"}[kind]; !slices.Contains(kinds, k) {
				kinds = append(kinds, k)
			}
		}
		comCall(one, 2)
	}
}

func openLink(address string) {
	const normal = 1
	if err := windows.ShellExecute(0, text16("open"), text16(address), nil, nil, normal); err != nil {
		note("can't open something: %v", err)
	}
}

// reveal shows a file in its folder.
func reveal(path string) {
	c := exec.Command("explorer.exe")
	c.SysProcAttr = &syscall.SysProcAttr{CmdLine: `explorer.exe /select,"` + path + `"`}
	if err := c.Start(); err == nil {
		go c.Wait()
	}
}

var getOpenFileName = windows.NewLazySystemDLL("comdlg32.dll").NewProc("GetOpenFileNameW")

type openFileName struct {
	size                         uint32
	owner, instance              uintptr
	filter, customFilter         *uint16
	maxCustomFilter, filterIndex uint32
	file                         *uint16
	maxFile                      uint32
	fileTitle                    *uint16
	maxFileTitle                 uint32
	initialFolder, title         *uint16
	flags                        uint32
	fileOffset, fileExtension    uint16
	defaultExtension             *uint16
	data, hook                   uintptr
	template                     *uint16
	reserved                     uintptr
	reserved2, moreFlags         uint32
}

// chooseFiles lets the user pick files. The answer comes on the main thread, and not at all if there is none.
func chooseFiles(owner uintptr, then func([]string)) {
	go func() {
		runtime.LockOSThread() // the box needs a thread for itself, which ends with this
		if ole.CoInitializeEx(0, ole.COINIT_APARTMENTTHREADED) == nil {
			defer ole.CoUninitialize()
		}
		const explorer, several, exists, noChange, hideReadOnly, noRecent = 0x80000, 0x200, 0x1000, 0x8, 0x4, 0x02000000
		b := make([]uint16, 1<<16)
		o := openFileName{owner: owner, file: &b[0], maxFile: uint32(len(b)), title: text16("Choose files to send"), flags: explorer | several | exists | noChange | hideReadOnly | noRecent}
		o.size = uint32(unsafe.Sizeof(o))
		if r, _, _ := getOpenFileName.Call(uintptr(unsafe.Pointer(&o))); r == 0 {
			return
		}
		files := chosenFiles(b)
		onMain(func() { then(files) })
	}()
}

// chosenFiles: one path, or a folder and then the names in it.
func chosenFiles(b []uint16) []string {
	var parts []string
	for len(b) > 0 && b[0] != 0 {
		n := slices.Index(b, 0)
		if n < 0 {
			break
		}
		parts = append(parts, windows.UTF16ToString(b[:n]))
		b = b[n+1:]
	}
	if len(parts) < 2 {
		return parts
	}
	for i, name := range parts[1:] {
		parts[i+1] = filepath.Join(parts[0], name)
	}
	return parts[1:]
}

var (
	gdi32        = windows.NewLazySystemDLL("gdi32.dll")
	getDIBits    = gdi32.NewProc("GetDIBits")
	deleteObject = gdi32.NewProc("DeleteObject")
	createDC     = gdi32.NewProc("CreateCompatibleDC")
	deleteDC     = gdi32.NewProc("DeleteDC")
	itemFromPath = shell32.NewProc("SHCreateItemFromParsingName")
)

// filePicture is what Explorer shows for a file, as an address for the page: a small picture of what is in it, or else its icon.
func filePicture(path string) (address string, thumbnail bool) {
	runtime.LockOSThread()
	if ole.CoInitializeEx(0, ole.COINIT_APARTMENTTHREADED) == nil {
		defer ole.CoUninitialize()
	}
	defer runtime.UnlockOSThread()
	factoryID := ole.NewGUID("{BCC18B79-BA16-442F-80C4-8A59C30C463B}")
	var factory unsafe.Pointer
	if r, _, _ := itemFromPath.Call(uintptr(unsafe.Pointer(text16(path))), 0, uintptr(unsafe.Pointer(factoryID)), uintptr(unsafe.Pointer(&factory))); r != 0 || factory == nil {
		return "", false
	}
	defer comCall(factory, 2)
	const getImage, thumbnailOnly, iconOnly, side = 3, 0x8, 0x4, 256
	for _, how := range []uintptr{thumbnailOnly, iconOnly} {
		var bitmap uintptr
		if comCall(factory, getImage, side|side<<32, how, uintptr(unsafe.Pointer(&bitmap))) != 0 || bitmap == 0 {
			continue
		}
		p := bitmapPicture(bitmap)
		deleteObject.Call(bitmap)
		var out bytes.Buffer
		if p != nil && png.Encode(&out, p) == nil {
			return "data:image/png;base64," + base64.StdEncoding.EncodeToString(out.Bytes()), how == thumbnailOnly
		}
	}
	return "", false
}

func bitmapPicture(bitmap uintptr) image.Image {
	dc, _, _ := createDC.Call(0)
	defer deleteDC.Call(dc)
	head := make([]byte, 40+1024)
	binary.LittleEndian.PutUint32(head, 40)
	if r, _, _ := getDIBits.Call(dc, bitmap, 0, 0, 0, uintptr(unsafe.Pointer(&head[0])), 0); r == 0 {
		return nil
	}
	w, h := int(int32(binary.LittleEndian.Uint32(head[4:]))), int(int32(binary.LittleEndian.Uint32(head[8:])))
	h = max(h, -h)
	if w < 1 || h < 1 || w > 4096 || h > 4096 {
		return nil
	}
	clear(head)
	binary.LittleEndian.PutUint32(head, 40)
	binary.LittleEndian.PutUint32(head[4:], uint32(w))
	down := int32(-h)
	binary.LittleEndian.PutUint32(head[8:], uint32(down))
	binary.LittleEndian.PutUint16(head[12:], 1)
	binary.LittleEndian.PutUint16(head[14:], 32)
	p := image.NewRGBA(image.Rect(0, 0, w, h)) // its colours are multiplied with the opacity, as Windows's are
	if r, _, _ := getDIBits.Call(dc, bitmap, 0, uintptr(h), uintptr(unsafe.Pointer(&p.Pix[0])), uintptr(unsafe.Pointer(&head[0])), 0); r == 0 {
		return nil
	}
	clearPart := false
	for i := 0; i < len(p.Pix); i += 4 {
		p.Pix[i], p.Pix[i+2] = p.Pix[i+2], p.Pix[i]
		clearPart = clearPart || p.Pix[i+3] != 0
	}
	if !clearPart { // a bitmap that knows nothing about opacity
		for i := 3; i < len(p.Pix); i += 4 {
			p.Pix[i] = 255
		}
	}
	return p
}
