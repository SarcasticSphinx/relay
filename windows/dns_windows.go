package main

import (
	"fmt"
	"net"
	"regexp"
	"strconv"
	"strings"
	"sync"
	"syscall"
	"time"
	"unsafe"

	"golang.org/x/sys/windows"
)

// Windows itself shows this PC to phones on the same network and looks for them (DNS-SD), so no other program of its kind and
// no hole in the firewall is needed for that.

var (
	dnsapi           = windows.NewLazySystemDLL("dnsapi.dll")
	dnsRegister      = dnsapi.NewProc("DnsServiceRegister")
	dnsDeregister    = dnsapi.NewProc("DnsServiceDeRegister")
	dnsBrowse        = dnsapi.NewProc("DnsServiceBrowse")
	dnsBrowseCancel  = dnsapi.NewProc("DnsServiceBrowseCancel")
	dnsResolve       = dnsapi.NewProc("DnsServiceResolve")
	dnsResolveCancel = dnsapi.NewProc("DnsServiceResolveCancel")
	dnsFreeInstance  = dnsapi.NewProc("DnsServiceFreeInstance")
	dnsFree          = dnsapi.NewProc("DnsFree")
)

const (
	phoneType, computerType = "_relay-phone._tcp.local", "_relay-share._tcp.local"
	requestPending          = 9506
)

type dnsInstance struct {
	name, host             *uint16
	ip4                    *[4]byte
	ip6                    *[16]byte
	port, priority, weight uint16
	count                  uint32
	keys, values           **uint16
	network                uint32
}

type dnsRegisterRequest struct {
	version, network uint32
	instance         *dnsInstance
	done             uintptr
	context          uintptr
	credentials      uintptr
	unicast          int32
}

// dnsRequest is for looking for a kind of service, or for one by its name.
type dnsRequest struct {
	version, network uint32
	name             *uint16
	done             uintptr
	context          uintptr
}

type dnsCancel struct{ reserved uintptr }

// Windows calls back with a number, because it must not keep pointers into this program's memory.
var dnsCalls = struct {
	sync.Mutex
	last uintptr
	all  map[uintptr]func(status uint32, what unsafe.Pointer)
}{all: map[uintptr]func(uint32, unsafe.Pointer){}}

var dnsDone = sync.OnceValue(func() uintptr {
	return syscall.NewCallback(func(status, context uintptr, what unsafe.Pointer) uintptr {
		dnsCalls.Lock()
		f := dnsCalls.all[context]
		dnsCalls.Unlock()
		if f != nil {
			f(uint32(status), what)
		}
		return 0
	})
})

func dnsCall(f func(uint32, unsafe.Pointer)) uintptr {
	dnsCalls.Lock()
	defer dnsCalls.Unlock()
	dnsCalls.last++
	dnsCalls.all[dnsCalls.last] = f
	return dnsCalls.last
}

func dnsForget(id uintptr) {
	dnsCalls.Lock()
	defer dnsCalls.Unlock()
	delete(dnsCalls.all, id)
}

// announcement shows this PC to phones until it is ended.
type announcement struct {
	request *dnsRegisterRequest
	kept    []any
}

func announce(name string, port uint16, about [][2]string) *announcement {
	var keys, values []*uint16
	for _, a := range about {
		keys, values = append(keys, text16(a[0])), append(values, text16(a[1]))
	}
	i := &dnsInstance{name: text16(serviceName(name) + "." + computerType), host: text16(computerName() + ".local"), port: port, count: uint32(len(about)), keys: &keys[0], values: &values[0]}
	r := &dnsRegisterRequest{version: 1, instance: i, done: dnsDone()}
	r.context = dnsCall(func(status uint32, what unsafe.Pointer) {
		if what != nil {
			dnsFreeInstance.Call(uintptr(what))
		}
		note("shown to nearby phones, or no longer: %d", status)
	})
	if status, _, _ := dnsRegister.Call(uintptr(unsafe.Pointer(r)), 0); status != requestPending {
		note("can't be shown to nearby phones: %d", status)
		dnsForget(r.context)
		return nil
	}
	return &announcement{r, []any{keys, values, i}}
}

func (a *announcement) end() {
	if a != nil {
		dnsDeregister.Call(uintptr(unsafe.Pointer(a.request)), 0)
		// Windows still uses it for a moment.
		time.AfterFunc(time.Minute, func() { dnsForget(a.request.context); a.kept = nil })
	}
}

// dnsFinder finds phones with Relay on the same network. Used on the main thread.
type dnsFinder struct {
	onChange func()
	// kind is what to look for.
	kind    string
	running *dnsSearch
	found   map[string]*dnsEntry
}

type dnsSearch struct {
	request *dnsRequest
	cancel  *dnsCancel
	tick    *time.Timer
}

type dnsEntry struct {
	phone  foundPhone
	known  bool
	misses int
	asking bool
}

func newFinder() *dnsFinder {
	return &dnsFinder{onChange: func() {}, kind: phoneType, found: map[string]*dnsEntry{}}
}

func (f *dnsFinder) phones() []foundPhone {
	seen := map[string]int{}
	var all []foundPhone
	for _, e := range f.found {
		if !e.known {
			continue
		}
		if i, twice := seen[e.phone.id]; twice {
			all[i].addresses = append(all[i].addresses, e.phone.addresses...)
			continue
		}
		seen[e.phone.id] = len(all)
		p := e.phone
		p.addresses = append([]string(nil), p.addresses...)
		all = append(all, p)
	}
	return all
}

func (f *dnsFinder) start() {
	if f.running != nil {
		return
	}
	s := &dnsSearch{request: &dnsRequest{version: 1, name: text16(f.kind), done: dnsDone()}, cancel: &dnsCancel{}}
	s.request.context = dnsCall(func(status uint32, what unsafe.Pointer) {
		if what == nil {
			return
		}
		type answer struct {
			name string
			here bool
		}
		var all []answer
		for r := (*windows.DNSRecord)(what); r != nil; r = r.Next {
			if r.Type == windows.DNS_TYPE_PTR {
				if to := (*windows.DNSPTRData)(unsafe.Pointer(&r.Data[0])).Host; to != nil {
					all = append(all, answer{windows.UTF16PtrToString(to), r.Ttl > 0})
				}
			}
		}
		const recordList = 1
		dnsFree.Call(uintptr(what), recordList)
		onMain(func() {
			for _, a := range all {
				if f.running == s && strings.HasSuffix(strings.ToLower(a.name), "."+f.kind) {
					f.changed(a.name, a.here)
				}
			}
		})
	})
	if status, _, _ := dnsBrowse.Call(uintptr(unsafe.Pointer(s.request)), uintptr(unsafe.Pointer(s.cancel))); status != requestPending {
		note("can't look for phones: %d", status)
		dnsForget(s.request.context)
		return
	}
	f.running = s
	f.again(s)
}

// again asks those that were found whether they are still there. Not every phone says so when it goes.
func (f *dnsFinder) again(s *dnsSearch) {
	s.tick = after(12*time.Second, func() {
		if f.running != s {
			return
		}
		f.lookAgain()
		f.again(s)
	})
}

func (f *dnsFinder) lookAgain() {
	for name := range f.found {
		f.ask(name)
	}
}

func (f *dnsFinder) stop() {
	s := f.running
	if s == nil {
		return
	}
	f.running, f.found = nil, map[string]*dnsEntry{}
	s.tick.Stop()
	dnsBrowseCancel.Call(uintptr(unsafe.Pointer(s.cancel)))
	time.AfterFunc(time.Minute, func() { dnsForget(s.request.context); s.cancel = nil })
}

func (f *dnsFinder) changed(name string, here bool) {
	if !here {
		if f.found[name] != nil {
			delete(f.found, name)
			f.onChange()
		}
		return
	}
	if f.found[name] == nil {
		f.found[name] = &dnsEntry{}
	}
	f.ask(name)
}

var phoneID = regexp.MustCompile(`^[0-9a-f]{16}$`)

func (f *dnsFinder) ask(name string) {
	e := f.found[name]
	if e == nil || e.asking {
		return
	}
	e.asking = true
	resolve(name, 5*time.Second, func(p *foundPhone) {
		onMain(func() {
			e.asking = false
			if f.found[name] != e {
				return
			}
			if p == nil || !phoneID.MatchString(p.id) {
				if e.misses++; e.misses >= 2 {
					delete(f.found, name)
					if e.known {
						f.onChange()
					}
				}
				return
			}
			// The list has names in small letters, this answer has them as they are.
			if len(p.name) <= len(f.kind)+1 {
				p.name = name
			}
			p.name = cleanName(unescape(p.name[:len(p.name)-len(f.kind)-1]))
			same := e.known && fmt.Sprint(e.phone) == fmt.Sprint(*p)
			e.phone, e.known, e.misses = *p, true, 0
			if !same {
				f.onChange()
			}
		})
	})
}

// resolve asks for the address of a service and what it says about itself. Answers once, on another thread; nil if it is gone.
func resolve(name string, most time.Duration, answer func(*foundPhone)) {
	r, cancel := &dnsRequest{version: 1, name: text16(name), done: dnsDone()}, &dnsCancel{}
	var once sync.Once
	var timer *time.Timer
	ready := make(chan struct{})
	r.context = dnsCall(func(status uint32, what unsafe.Pointer) {
		<-ready
		var p *foundPhone
		if what != nil {
			if status == 0 {
				p = readInstance((*dnsInstance)(what))
			}
			dnsFreeInstance.Call(uintptr(what))
		}
		once.Do(func() {
			timer.Stop()
			answer(p)
		})
		time.AfterFunc(time.Minute, func() { dnsForget(r.context); cancel.reserved = 0 })
	})
	status, _, _ := dnsResolve.Call(uintptr(unsafe.Pointer(r)), uintptr(unsafe.Pointer(cancel)))
	if status != requestPending {
		dnsForget(r.context)
		go answer(nil)
		return
	}
	timer = time.AfterFunc(most, func() {
		once.Do(func() {
			dnsResolveCancel.Call(uintptr(unsafe.Pointer(cancel)))
			answer(nil)
		})
	})
	close(ready)
}

func readInstance(i *dnsInstance) *foundPhone {
	if i.ip4 == nil || i.port == 0 {
		return nil
	}
	p := &foundPhone{addresses: []string{net.JoinHostPort(net.IP(i.ip4[:]).String(), strconv.Itoa(int(i.port)))}}
	if i.name != nil {
		p.name = strings.TrimSuffix(windows.UTF16PtrToString(i.name), ".")
	}
	if i.count > 0 && i.count < 100 && i.keys != nil && i.values != nil {
		keys, values := unsafe.Slice(i.keys, i.count), unsafe.Slice(i.values, i.count)
		for n := range keys {
			if keys[n] == nil || values[n] == nil {
				continue
			}
			switch v := windows.UTF16PtrToString(values[n]); strings.ToLower(windows.UTF16PtrToString(keys[n])) {
			case "id":
				p.id = v
			case "p":
				p.paired = v
			}
		}
	}
	return p
}

// unescape undoes what DNS does to unusual characters in names: `\.` and `\032`.
func unescape(s string) string {
	var out []byte
	for i := 0; i < len(s); i++ {
		if s[i] != '\\' || i+1 == len(s) {
			out = append(out, s[i])
			continue
		}
		if i+3 < len(s) {
			if n, err := strconv.ParseUint(s[i+1:i+4], 10, 8); err == nil {
				out = append(out, byte(n))
				i += 3
				continue
			}
		}
		i++
		out = append(out, s[i])
	}
	return string(out)
}
