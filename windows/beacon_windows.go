package main

import (
	"errors"
	"syscall"
	"time"
	"unsafe"

	"github.com/go-ole/go-ole"
	"github.com/saltosystems/winrt-go"
	gatt "github.com/saltosystems/winrt-go/windows/devices/bluetooth/genericattributeprofile"
	"github.com/saltosystems/winrt-go/windows/foundation"
)

// beacon lets the phone find this PC for a moment, so that Android can link the two as companion devices. There is nothing to
// read or write behind it. Used on the main thread.
type beacon struct {
	stop chan struct{}
}

func (b *beacon) set(on bool) {
	if b.stop != nil {
		close(b.stop)
		b.stop = nil
	}
	if !on {
		return
	}
	stop := make(chan struct{})
	b.stop = stop
	go func() {
		err := showBeacon(stop)
		note("findable by the phone: %v", err == nil)
		if err != nil {
			note("%v", err)
		}
	}()
}

// showBeacon returns when it has ended.
func showBeacon(stop chan struct{}) error {
	b := beaconUUID.BytesBigEndian()
	id := syscall.GUID{Data1: uint32(b[0])<<24 | uint32(b[1])<<16 | uint32(b[2])<<8 | uint32(b[3]), Data2: uint16(b[4])<<8 | uint16(b[5]), Data3: uint16(b[6])<<8 | uint16(b[7])}
	copy(id.Data4[:], b[8:])
	making, err := gatt.GattServiceProviderCreateAsync(id)
	if err != nil {
		return err
	}
	defer making.Release()
	if err := finish(making, gatt.SignatureGattServiceProviderResult); err != nil {
		return err
	}
	p, err := making.GetResults()
	if err != nil {
		return err
	}
	result := (*gatt.GattServiceProviderResult)(p)
	defer result.Release()
	if code, err := result.GetError(); err != nil || code != 0 {
		return errors.New("this PC's Bluetooth can't be seen by others")
	}
	provider, err := result.GetServiceProvider()
	if err != nil {
		return err
	}
	defer provider.Release()
	how, err := gatt.NewGattServiceProviderAdvertisingParameters()
	if err != nil {
		return err
	}
	defer how.Release()
	how.SetIsConnectable(true)
	how.SetIsDiscoverable(true)
	if err := provider.StartAdvertisingWithParameters(how); err != nil {
		return err
	}
	defer provider.StopAdvertising()
	select {
	case <-stop:
	case <-time.After(2 * time.Minute):
	}
	return nil
}

// finish waits for something that Windows does meanwhile. signature is that of its result.
func finish(op *foundation.IAsyncOperation, signature string) error {
	over := make(chan foundation.AsyncStatus, 1)
	id := winrt.ParameterizedInstanceGUID(foundation.GUIDAsyncOperationCompletedHandler, signature)
	h := foundation.NewAsyncOperationCompletedHandler(ole.NewGUID(id), func(_ *foundation.AsyncOperationCompletedHandler, _ *foundation.IAsyncOperation, s foundation.AsyncStatus) {
		over <- s
	})
	defer h.Release()
	if err := op.SetCompleted(h); err != nil {
		return err
	}
	select {
	case s := <-over:
		if s != foundation.AsyncStatusCompleted {
			return errors.New("Windows couldn't do it")
		}
		return nil
	case <-time.After(20 * time.Second):
		return errors.New("Windows doesn't answer")
	}
}

var _ unsafe.Pointer
