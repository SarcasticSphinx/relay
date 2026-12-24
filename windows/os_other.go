//go:build !windows

package main

import "os"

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

func protect(b []byte) ([]byte, error)   { return b, nil }
func unprotect(b []byte) ([]byte, error) { return b, nil }
