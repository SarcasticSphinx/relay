package main

import (
	"encoding/binary"
	"math"
)

// disc is one of the logo's three. The one in front cuts a gap into the one behind it.
type disc struct{ x, y, r, cutX, cutY, cutR float64 }

var logoDiscs = []disc{{4.5, 12.3, 2.9, 7.9, 9.9, 5.5}, {7.9, 9.9, 4.3, 12.8, 6.5, 6.9}, {12.8, 6.5, 5.7, 0, 0, 0}}

// logoIcon is the logo in one colour for the taskbar, as Windows keeps icons: a header, rows of blue, green, red and opacity from
// the bottom up, and a mask that is not used.
func logoIcon(size int, white bool, opacity float64) []byte {
	const fine = 8
	out := make([]byte, 40, 40+size*size*4+size*((size+31)/32*4))
	binary.LittleEndian.PutUint32(out, 40)
	binary.LittleEndian.PutUint32(out[4:], uint32(size))
	binary.LittleEndian.PutUint32(out[8:], uint32(2*size))
	binary.LittleEndian.PutUint16(out[12:], 1)
	binary.LittleEndian.PutUint16(out[14:], 32)
	ink := byte(0x1b)
	if white {
		ink = 0xff
	}
	scale := 17.6 / float64(size)
	for y := size - 1; y >= 0; y-- {
		for x := range size {
			hits := 0
			for i := range fine * fine {
				px := 10.05 + (float64(x)+(float64(i%fine)+.5)/fine-float64(size)/2)*scale
				py := 8 + (float64(y)+(float64(i/fine)+.5)/fine-float64(size)/2)*scale
				for _, d := range logoDiscs {
					if math.Hypot(px-d.x, py-d.y) <= d.r && math.Hypot(px-d.cutX, py-d.cutY) > d.cutR {
						hits++
						break
					}
				}
			}
			out = append(out, ink, ink, ink, byte(math.Round(255*opacity*float64(hits)/(fine*fine))))
		}
	}
	return append(out, make([]byte, size*((size+31)/32*4))...)
}
