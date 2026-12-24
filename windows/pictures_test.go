package main

import (
	"bytes"
	"encoding/binary"
	"image"
	"image/color"
	"image/png"
	"os"
	"path/filepath"
	"testing"
	"time"
)

func gradient(w, h int) *image.RGBA {
	p := image.NewRGBA(image.Rect(0, 0, w, h))
	for y := range h {
		for x := range w {
			p.SetRGBA(x, y, color.RGBA{uint8(x), uint8(y), uint8(x * y), 255})
		}
	}
	return p
}

func samePixels(a, b image.Image) bool {
	if a.Bounds().Size() != b.Bounds().Size() {
		return false
	}
	for y := range a.Bounds().Dy() {
		for x := range a.Bounds().Dx() {
			r, g, bl, _ := a.At(x, y).RGBA()
			r2, g2, b2, _ := b.At(x, y).RGBA()
			if r != r2 || g != g2 || bl != b2 {
				return false
			}
		}
	}
	return true
}

func TestPictures(t *testing.T) {
	p := gradient(37, 23)
	dib := toDIB(p)
	back, err := fromDIB(dib)
	check(t, "a picture survives the clipboard", err == nil && samePixels(p, back))

	// As Windows makes them from a screenshot: the colours' places follow the header.
	fields := join(dib[:40], []byte{0, 0, 255, 0, 0, 255, 0, 0, 255, 0, 0, 0}, dib[40:])
	binary.LittleEndian.PutUint32(fields[16:], 3)
	back, err = fromDIB(fields)
	check(t, "one with colour masks, too", err == nil && samePixels(p, back))

	// Three bytes for each point, from the top down.
	small := bytes.Clone(dib[:40])
	binary.LittleEndian.PutUint16(small[14:], 24)
	up := int32(-23)
	binary.LittleEndian.PutUint32(small[8:], uint32(up))
	for y := range 23 {
		row := make([]byte, (37*3+3)&^3)
		for x := range 37 {
			c := p.RGBAAt(x, y)
			row[x*3], row[x*3+1], row[x*3+2] = c.B, c.G, c.R
		}
		small = append(small, row...)
	}
	back, err = fromDIB(small)
	check(t, "one with 24 bits from the top down", err == nil && samePixels(p, back))

	for n := range len(dib) {
		if n%97 == 0 || n < 60 {
			if _, err := fromDIB(dib[:n]); err == nil {
				t.Error("FAIL a picture that is cut short is refused")
			}
		}
	}
	huge := bytes.Clone(dib)
	binary.LittleEndian.PutUint32(huge[4:], 0x7fffffff)
	binary.LittleEndian.PutUint32(huge[8:], 0x7fffffff)
	_, err = fromDIB(huge)
	check(t, "one that claims to be huge is refused", err != nil)

	s := shrink(gradient(4000, 3000))
	size, _, err := image.DecodeConfig(bytes.NewReader(s))
	check(t, "a large picture becomes smaller", err == nil && size.Width*size.Height <= maxPixels && size.Width*3 >= size.Height*4-4 && len(s) <= maxPicture)
	asPNG, asDIB, err := expand(s)
	one, _ := openPicture(asPNG)
	two, _ := fromDIB(asDIB)
	check(t, "both formats show the same", err == nil && samePixels(one, two))
	_, _, err = expand([]byte("no picture"))
	check(t, "anything else is refused", err != nil && shrink(image.NewRGBA(image.Rect(0, 0, 0, 0))) == nil)
}

func TestScreenshots(t *testing.T) {
	folder := t.TempDir()
	save := func(name string, w int, made time.Time) {
		var b bytes.Buffer
		png.Encode(&b, gradient(w, 20))
		path := filepath.Join(folder, name)
		if made.IsZero() {
			os.WriteFile(path, b.Bytes(), 0o600)
			return
		}
		// It gets its age elsewhere. In the folder it would be a new picture until then.
		elsewhere := filepath.Join(t.TempDir(), name)
		os.WriteFile(elsewhere, b.Bytes(), 0o600)
		os.Chtimes(elsewhere, made, made)
		if err := os.Rename(elsewhere, path); err != nil {
			t.Fatal(err)
		}
	}
	save("before.png", 30, time.Time{})
	time.Sleep(50 * time.Millisecond)
	var got []int
	s := &screenshots{folder: func() string { return folder }, onPicture: func(p []byte) {
		size, _, _ := image.DecodeConfig(bytes.NewReader(p))
		got = append(got, size.Width)
	}}
	are := func(want ...int) bool {
		ok := false
		for end := time.Now().Add(5 * time.Second); !ok && time.Now().Before(end); time.Sleep(20 * time.Millisecond) {
			mainly(func() { ok = len(got) == len(want) && (len(got) == 0 || got[len(got)-1] == want[len(want)-1]) })
		}
		return ok
	}
	mainly(func() { s.watch(true); s.watch(true) })
	time.Sleep(300 * time.Millisecond)
	save("one.png", 40, time.Time{})
	check(t, "a new screenshot is noticed, not one from before", are(40))

	// Windows makes the file first and fills it afterwards.
	var b bytes.Buffer
	png.Encode(&b, gradient(50, 20))
	f, _ := os.Create(filepath.Join(folder, "two.PNG"))
	f.Write(b.Bytes()[:60])
	time.Sleep(500 * time.Millisecond)
	f.Write(b.Bytes()[60:])
	f.Close()
	check(t, "one that takes a while to be saved, too", are(40, 50))

	save("old.png", 60, time.Now().Add(-time.Hour))
	os.WriteFile(filepath.Join(folder, "words.txt"), []byte("words"), 0o600)
	time.Sleep(time.Second)
	check(t, "an old picture and other files are left alone", are(40, 50))

	mainly(func() { s.watch(false) })
	save("off.png", 70, time.Time{})
	time.Sleep(700 * time.Millisecond)
	check(t, "nothing happens while it is off", are(40, 50))
	mainly(func() { s.watch(true) })
	time.Sleep(300 * time.Millisecond)
	save("again.png", 80, time.Time{})
	check(t, "and only new ones once it is on again", are(40, 50, 80))
	mainly(func() { s.watch(false) })
}
