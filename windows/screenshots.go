package main

import (
	"os"
	"path/filepath"
	"slices"
	"strings"
	"time"
)

// screenshots notices new pictures in the folder where Windows saves screenshots.
type screenshots struct {
	// folder can change while Relay runs. Empty if there is none.
	folder func() string
	// onPicture gets a new one, already made smaller. On the main thread.
	onPicture func([]byte)
	stop      chan struct{}
}

func (s *screenshots) watch(on bool) {
	if on == (s.stop != nil) {
		return
	}
	if !on {
		close(s.stop)
		s.stop = nil
		return
	}
	stop := make(chan struct{})
	s.stop = stop
	newest := time.Now()
	go func() {
		for {
			folder := s.folder()
			// It comes back after a while, too, to see whether the folder is still the right one.
			if folder == "" || !waitForChange(folder, time.Minute, stop) {
				select {
				case <-stop:
					return
				case <-time.After(10 * time.Second):
				}
				continue
			}
			for try := range 10 {
				select {
				case <-stop:
					return
				case <-time.After(200 * time.Millisecond):
				}
				path, made := newestPicture(folder, newest)
				if path == "" {
					if try > 2 {
						break
					}
					continue
				}
				// One that is still being written can't be read yet.
				b, err := os.ReadFile(path)
				if err != nil {
					continue
				}
				p, err := openPicture(b)
				if err != nil {
					continue
				}
				newest = made
				if small := shrink(p); small != nil {
					onMain(func() {
						if s.stop == stop {
							s.onPicture(small)
						}
					})
				}
			}
		}
	}()
}

// newestPicture finds the latest picture that is newer than that.
func newestPicture(folder string, than time.Time) (path string, made time.Time) {
	all, _ := os.ReadDir(folder)
	for _, f := range all {
		if !f.Type().IsRegular() || !slices.Contains([]string{".png", ".jpg", ".jpeg"}, strings.ToLower(filepath.Ext(f.Name()))) {
			continue
		}
		if i, err := f.Info(); err == nil && i.ModTime().After(than) && i.Size() < 200<<20 {
			path, made, than = filepath.Join(folder, f.Name()), i.ModTime(), i.ModTime()
		}
	}
	return path, made
}
