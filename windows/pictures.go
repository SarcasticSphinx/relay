package main

import (
	"bytes"
	"encoding/binary"
	"image"
	"image/color"
	"image/draw"
	"image/jpeg"
	"image/png"
	"math"

	"golang.org/x/image/bmp"
	xdraw "golang.org/x/image/draw"
	_ "golang.org/x/image/webp"
)

const (
	// Enough for a whole PC or phone screen at full sharpness.
	maxPixels = 5_500_000
	// No picture that is meant for the clipboard is larger than this. It would take too much memory.
	maxOpened = 100_000_000
)

func openPicture(b []byte) (image.Image, error) {
	size, _, err := image.DecodeConfig(bytes.NewReader(b))
	if err != nil {
		return nil, err
	}
	if size.Width*size.Height > maxOpened {
		return nil, errBadData
	}
	p, _, err := image.Decode(bytes.NewReader(b))
	return p, err
}

// shrink makes a picture small enough for Bluetooth: a JPEG, or a PNG where that is smaller, as for a screenshot of text.
func shrink(p image.Image) []byte {
	b := p.Bounds()
	w, h := b.Dx(), b.Dy()
	if w < 1 || h < 1 {
		return nil
	}
	if scale := math.Sqrt(maxPixels / float64(w) / float64(h)); scale < 1 {
		w, h = max(1, int(float64(w)*scale)), max(1, int(float64(h)*scale))
	}
	// A JPEG can't be seen through, so what is behind has to be white and not black.
	flat := image.NewRGBA(image.Rect(0, 0, w, h))
	draw.Draw(flat, flat.Bounds(), image.White, image.Point{}, draw.Src)
	if w == b.Dx() && h == b.Dy() {
		draw.Draw(flat, flat.Bounds(), p, b.Min, draw.Over)
	} else {
		xdraw.CatmullRom.Scale(flat, flat.Bounds(), p, b, draw.Over, nil)
	}
	var small []byte
	for _, quality := range []int{85, 70, 50, 30} {
		var out bytes.Buffer
		if jpeg.Encode(&out, flat, &jpeg.Options{Quality: quality}) != nil {
			return nil
		}
		if small = out.Bytes(); len(small) <= maxPicture {
			break
		}
	}
	var sharp bytes.Buffer
	if (&png.Encoder{CompressionLevel: png.DefaultCompression}).Encode(&sharp, flat) == nil && sharp.Len() < len(small) {
		return sharp.Bytes()
	}
	return small
}

// expand turns a picture from the phone into the two formats that every Windows app can paste.
func expand(b []byte) (asPNG, asDIB []byte, err error) {
	p, err := openPicture(b)
	if err != nil {
		return nil, nil, err
	}
	// The same colours in both, also where the phone's format rounds them.
	plain := image.NewNRGBA(image.Rect(0, 0, p.Bounds().Dx(), p.Bounds().Dy()))
	draw.Draw(plain, plain.Bounds(), p, p.Bounds().Min, draw.Src)
	var out bytes.Buffer
	if err := (&png.Encoder{CompressionLevel: png.BestSpeed}).Encode(&out, plain); err != nil {
		return nil, nil, err
	}
	return out.Bytes(), toDIB(plain), nil
}

// toDIB is a picture as Windows keeps it in the clipboard: a header, then rows of blue, green, red and an unused byte, from the
// bottom up.
func toDIB(p image.Image) []byte {
	b := p.Bounds()
	w, h := b.Dx(), b.Dy()
	flat := image.NewRGBA(image.Rect(0, 0, w, h))
	draw.Draw(flat, flat.Bounds(), image.White, image.Point{}, draw.Src)
	draw.Draw(flat, flat.Bounds(), p, b.Min, draw.Over)
	out := make([]byte, 40, 40+w*h*4)
	binary.LittleEndian.PutUint32(out, 40)
	binary.LittleEndian.PutUint32(out[4:], uint32(w))
	binary.LittleEndian.PutUint32(out[8:], uint32(h))
	binary.LittleEndian.PutUint16(out[12:], 1)
	binary.LittleEndian.PutUint16(out[14:], 32)
	binary.LittleEndian.PutUint32(out[20:], uint32(w*h*4))
	for y := h - 1; y >= 0; y-- {
		row := flat.Pix[y*flat.Stride:][:w*4]
		for x := 0; x < len(row); x += 4 {
			out = append(out, row[x+2], row[x+1], row[x], 0)
		}
	}
	return out
}

// fromDIB opens a picture from the clipboard.
func fromDIB(b []byte) (image.Image, error) {
	if len(b) < 40 {
		return nil, errBadData
	}
	head := int(binary.LittleEndian.Uint32(b))
	w, h := int(int32(binary.LittleEndian.Uint32(b[4:]))), int(int32(binary.LittleEndian.Uint32(b[8:])))
	bits, packing, used := binary.LittleEndian.Uint16(b[14:]), binary.LittleEndian.Uint32(b[16:]), int(binary.LittleEndian.Uint32(b[32:]))
	down := h < 0
	if down {
		h = -h
	}
	if head < 40 || head > len(b) || w < 1 || h < 1 || w > maxOpened || h > maxOpened/w || used < 0 || used > 256 {
		return nil, errBadData
	}
	at := head
	masks := [3]uint32{0xff0000, 0xff00, 0xff}
	const fields = 3
	if packing == fields {
		if len(b) < 52 {
			return nil, errBadData
		}
		for i := range masks {
			masks[i] = binary.LittleEndian.Uint32(b[40+4*i:])
		}
		if head == 40 {
			at += 12
		}
	}
	if packing != 0 && packing != fields || bits != 24 && bits != 32 || packing == fields && bits != 32 || !whole(masks) {
		return oddDIB(b, head, int(bits), used, packing)
	}
	at += used * 4
	each := int(bits) / 8
	stride := (w*each + 3) &^ 3
	if at > len(b) || (len(b)-at)/stride < h {
		return nil, errBadData
	}
	p := image.NewRGBA(image.Rect(0, 0, w, h))
	for y := range h {
		from := h - 1 - y
		if down {
			from = y
		}
		row := b[at+from*stride:]
		for x := range w {
			var v uint32
			if each == 4 {
				v = binary.LittleEndian.Uint32(row[x*4:])
			} else {
				v = uint32(row[x*3]) | uint32(row[x*3+1])<<8 | uint32(row[x*3+2])<<16
			}
			p.SetRGBA(x, y, color.RGBA{part(v, masks[0]), part(v, masks[1]), part(v, masks[2]), 255})
		}
	}
	return p, nil
}

// whole: every colour has a byte of its own.
func whole(masks [3]uint32) bool {
	for _, m := range masks {
		if m != 0xff && m != 0xff00 && m != 0xff0000 && m != 0xff000000 {
			return false
		}
	}
	return true
}

func part(v, mask uint32) uint8 {
	for mask&1 == 0 {
		v, mask = v>>1, mask>>1
	}
	return uint8(v & mask)
}

// oddDIB is for rarer kinds, such as those with a list of colours. As a file they only have one more header.
func oddDIB(b []byte, head, bits, used int, packing uint32) (image.Image, error) {
	if bits <= 8 && used == 0 {
		used = 1 << bits
	}
	at := 14 + head + used*4
	file := append([]byte("BM"), make([]byte, 12)...)
	binary.LittleEndian.PutUint32(file[2:], uint32(14+len(b)))
	binary.LittleEndian.PutUint32(file[10:], uint32(at))
	return bmp.Decode(bytes.NewReader(append(file, b...)))
}
