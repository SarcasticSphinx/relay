//go:build !windows

package main

import (
	"os"
	"time"
)

// The app runs only on Windows. This is enough to test the protocol on other computers.

func main() { println("Relay for Windows runs only on Windows.") }

func freeSpace(string) (uint64, error) { return 1 << 40, nil }
func computerName() string             { n, _ := os.Hostname(); return n }
func setHidden(string, bool)           {}
func markForeign(string)               {}

// moveNew never replaces a file.
func moveNew(from, to string) error {
	if err := os.Link(from, to); err != nil {
		return err
	}
	return os.Remove(from)
}

func waitForChange(folder string, most time.Duration, stop chan struct{}) bool {
	before, err := os.Stat(folder)
	if err != nil {
		return false
	}
	for end := time.Now().Add(most); time.Now().Before(end); {
		select {
		case <-stop:
			return false
		case <-time.After(20 * time.Millisecond):
		}
		if now, err := os.Stat(folder); err != nil || !now.ModTime().Equal(before.ModTime()) {
			return err == nil
		}
	}
	return true
}

func protect(b []byte) ([]byte, error)   { return b, nil }
func unprotect(b []byte) ([]byte, error) { return b, nil }
