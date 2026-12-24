package main

import (
	"bytes"
	"encoding/binary"
	"image"
	"image/color"
	"testing"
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
