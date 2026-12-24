package main

import (
	"errors"
	"runtime"
	"strings"
	"sync"
	"sync/atomic"
	"time"
	"unsafe"

	"golang.org/x/sys/windows"
	ble "tinygo.org/x/bluetooth"
)

var (
	serviceUUID = relayUUID(1)
	rxUUID      = relayUUID(2)
	txUUID      = relayUUID(3)
	beaconUUID  = relayUUID(4)
)

func relayUUID(n byte) ble.UUID {
	return ble.NewUUID([16]byte{0x7B, 0x1E, 0, n, 0x5C, 0x0A, 0x4B, 0x7E, 0x9D, 0x43, 0xC1, 0x1B, 0xB2, 0x1D, 0x6E, 0x01})
}

// bluetooth finds the phone over Bluetooth LE, stays connected, and reconnects on its own. Its functions are called on the main
// thread, both ways; Windows's own calls wait, so they are on others.
type bluetooth struct {
	onReady, onDisconnected, onProblem func()
	onMessage                          func([]byte)
	// onRoom: everything handed over so far is sent.
	onRoom func()

	ready   bool
	problem string
	// lost is when another computer last took the phone.
	lost time.Time
	talk *talk
	// again ends a wait or a search that is under way.
	again chan struct{}
}

func newBluetooth() *bluetooth {
	return &bluetooth{onReady: func() {}, onDisconnected: func() {}, onProblem: func() {}, onMessage: func([]byte) {}, onRoom: func() {}, again: make(chan struct{}, 1)}
}

func (b *bluetooth) isReady() bool   { return b.ready }
func (b *bluetooth) trouble() string { return b.problem }
func (b *bluetooth) taken() bool     { return time.Since(b.lost) < shownTaken }

// shownTaken is longer than it takes to connect again and be refused again.
const shownTaken = 40 * time.Second

func (b *bluetooth) start() {
	started := make(chan error)
	go func() {
		// Windows's Bluetooth calls work on every thread for as long as one like this lives.
		runtime.LockOSThread()
		started <- ble.DefaultAdapter.Enable()
		select {}
	}()
	if err := <-started; err != nil {
		note("Bluetooth can't start: %v", err)
	}
	ble.DefaultAdapter.SetConnectHandler(func(d ble.Device, connected bool) {
		if !connected {
			onMain(func() {
				if t := b.talk; t != nil && t.address == d.Address {
					t.end()
				}
			})
		}
	})
	go b.run()
}

// look searches anew, for example because the PC woke up.
func (b *bluetooth) look() {
	select {
	case b.again <- struct{}{}:
	default:
	}
}

func (b *bluetooth) wait(most time.Duration) {
	select {
	case <-b.again:
	case <-time.After(most):
	}
}

func (b *bluetooth) say(problem string) {
	onMain(func() {
		if b.problem != problem {
			b.problem = problem
			b.onProblem()
		}
	})
}

func (b *bluetooth) run() {
	for {
		if !radioOn() {
			b.say("Bluetooth is off")
			b.wait(3 * time.Second)
			continue
		}
		b.say("")
		address, stop, err := b.scan()
		if err == nil && address != nil {
			if err := b.connect(*address, stop); err != nil {
				note("the phone's Bluetooth: %v", err)
			}
			b.wait(time.Second)
		}
		if err == nil {
			err = stop()
		}
		if err != nil {
			note("looking for the phone: %v", err)
			b.wait(5 * time.Second)
		}
	}
}

// scan looks for the phone for a minute. After that a new search starts, because one that runs for long may find nothing more.
// The search goes on until stop: Windows itself listens so rarely that it mostly misses the phone when it should connect.
func (b *bluetooth) scan() (address *ble.Address, stop func() error, err error) {
	found, over := make(chan ble.Address, 1), make(chan error, 1)
	go func() {
		over <- ble.DefaultAdapter.Scan(func(_ *ble.Adapter, r ble.ScanResult) {
			if r.HasServiceUUID(serviceUUID) {
				select {
				case found <- r.Address:
				default:
				}
			}
		})
	}()
	select {
	case err := <-over:
		return nil, nil, err
	case a := <-found:
		address = &a
	case <-b.again:
	case <-time.After(time.Minute):
	}
	return address, sync.OnceValue(func() error {
		ble.DefaultAdapter.StopScan()
		select {
		case <-over:
		case <-time.After(10 * time.Second):
			return errors.New("the search doesn't end")
		}
		return nil
	}), nil
}

// talk is one connection to the phone.
type talk struct {
	address ble.Address
	device  ble.Device
	// waiting messages, and a sign that there are some.
	mu      sync.Mutex
	waiting [][]byte
	some    chan struct{}
	over    chan struct{}
	once    sync.Once
	// open: the device can still be asked. Windows's objects must not be used after they are given back.
	open bool
	// heard is when something last came from the phone, in Unix seconds.
	heard atomic.Int64
}

func (t *talk) end() { t.once.Do(func() { close(t.over) }) }

func (t *talk) next() []byte {
	t.mu.Lock()
	defer t.mu.Unlock()
	if len(t.waiting) == 0 {
		return nil
	}
	m := t.waiting[0]
	t.waiting = t.waiting[1:]
	return m
}

func (t *talk) close() {
	t.end()
	t.mu.Lock()
	defer t.mu.Unlock()
	if t.open {
		t.open = false
		t.device.Disconnect()
	}
}

// within gives up on a connection where something takes too long. While a lot comes from the phone, its answer can be late.
func (t *talk) within(most time.Duration) (done func()) {
	var timer *time.Timer
	var mu sync.Mutex
	over := false
	mu.Lock()
	defer mu.Unlock()
	timer = time.AfterFunc(most, func() {
		mu.Lock()
		defer mu.Unlock()
		if over {
			return
		}
		if time.Now().Unix()-t.heard.Load() < 5 {
			timer.Reset(5 * time.Second)
			return
		}
		note("the phone doesn't respond")
		t.close()
	})
	return func() {
		mu.Lock()
		defer mu.Unlock()
		over = true
		timer.Stop()
	}
}

// characteristics are what the phone is written to and heard through. For a moment after an earlier connection Windows denies them
// (code 3). Asking again is much faster than connecting again.
func (t *talk) characteristics() ([]ble.DeviceCharacteristic, error) {
	for tries := 1; ; tries++ {
		services, err := t.device.DiscoverServices([]ble.UUID{serviceUUID})
		if err != nil {
			return nil, err
		}
		both, err := services[0].DiscoverCharacteristics([]ble.UUID{rxUUID, txUUID})
		if err == nil || tries == 12 || !strings.HasSuffix(err.Error(), "code 3") {
			return both, err
		}
		select {
		case <-t.over:
			return nil, err
		case <-time.After(400 * time.Millisecond):
		}
	}
}

// connect returns when the connection is over. It ends the search as soon as there is one.
func (b *bluetooth) connect(address ble.Address, stop func() error) error {
	device, err := ble.DefaultAdapter.Connect(address, ble.ConnectionParams{ConnectionTimeout: ble.NewDuration(15 * time.Second)})
	stop()
	if err != nil {
		return err
	}
	t := &talk{address: address, device: device, some: make(chan struct{}, 1), over: make(chan struct{}), open: true}
	defer t.close()
	started := t.within(20 * time.Second)
	defer started()
	both, err := t.characteristics()
	if err != nil {
		return err
	}
	rx, tx := both[0], both[1]
	var frames joiner
	announced := make(chan struct{})
	if err := tx.EnableNotifications(func(p []byte) {
		t.heard.Store(time.Now().Unix())
		<-announced
		onMain(func() {
			if b.talk == t {
				if m := frames.add(p); m != nil {
					b.onMessage(m)
				}
			}
		})
	}); err != nil {
		close(announced)
		return err
	}
	started()
	onMain(func() {
		b.talk, b.ready = t, true
		b.onReady()
	})
	close(announced)
	defer onMain(func() {
		if b.talk == t {
			b.talk, b.ready = nil, false
			b.onDisconnected()
		}
	})
	err = t.write(rx, func() { onMain(func() { b.onRoom() }) })
	// The phone refuses everything from a computer once another one has connected.
	if err != nil && strings.Contains(err.Error(), "ATT error (code 0x0001)") {
		onMain(func() {
			b.lost = time.Now()
			b.onProblem()
		})
		time.AfterFunc(shownTaken+time.Second, func() { onMain(func() { b.onProblem() }) })
	}
	return err
}

// write sends messages until the connection ends.
func (t *talk) write(rx ble.DeviceCharacteristic, room func()) error {
	const canWriteOnly = 0x04
	quick := rx.Properties()&canWriteOnly != 0
	hurried := false
	calm := time.NewTimer(0)
	defer calm.Stop()
	for {
		m := t.next()
		if m == nil {
			select {
			case <-t.over:
				return nil
			case <-t.some:
			case <-calm.C:
				if hurried {
					hurried = false
					t.ask(ble.ConnectionPriorityBalanced)
				}
			}
			continue
		}
		size := 20
		t.mu.Lock()
		if t.open {
			if mtu, err := rx.GetMTU(); err == nil && mtu > 23 {
				size = min(int(mtu)-3, 500)
			}
		}
		t.mu.Unlock()
		packets := split(m, size)
		if len(packets) > 8 && !hurried {
			hurried = true
			t.ask(ble.ConnectionPriorityThroughput)
		}
		calm.Reset(5 * time.Second)
		for i, p := range packets {
			select {
			case <-t.over:
				return nil
			default:
			}
			done := t.within(15 * time.Second)
			var err error
			// The phone answers only the last packet of a message, which is much faster for pictures.
			if i == len(packets)-1 || !quick {
				_, err = rx.Write(p)
			} else {
				_, err = rx.WriteWithoutResponse(p)
			}
			if done(); err != nil {
				return err
			}
		}
		t.mu.Lock()
		empty := len(t.waiting) == 0
		t.mu.Unlock()
		if empty {
			room()
		}
	}
}

// ask for a faster connection, or one that needs less power. Before Windows 11 there is no way to.
func (t *talk) ask(p ble.ConnectionPriority) {
	t.mu.Lock()
	defer t.mu.Unlock()
	if t.open {
		if err := t.device.RequestConnectionParams(ble.ConnectionParams{Priority: p}); err != nil {
			note("connection speed: %v", err)
		}
	}
}

func (b *bluetooth) send(m []byte) {
	t := b.talk
	if t == nil {
		return
	}
	t.mu.Lock()
	t.waiting = append(t.waiting, m)
	t.mu.Unlock()
	select {
	case t.some <- struct{}{}:
	default:
	}
}

var (
	bthprops       = windows.NewLazySystemDLL("bthprops.cpl")
	findFirstRadio = bthprops.NewProc("BluetoothFindFirstRadio")
	findRadioClose = bthprops.NewProc("BluetoothFindRadioClose")
)

// radioOn is false when Bluetooth is off, or this PC has none.
func radioOn() bool {
	size := uint32(4)
	var radio windows.Handle
	find, _, _ := findFirstRadio.Call(uintptr(unsafe.Pointer(&size)), uintptr(unsafe.Pointer(&radio)))
	if find == 0 {
		return false
	}
	windows.CloseHandle(radio)
	findRadioClose.Call(find)
	return true
}
