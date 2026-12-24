// Command icon draws Relay's icon for Windows, as ../../mac/icon.py does for the Mac. Usage: go run ./icon winres/relay.ico
package main

import (
	"bytes"
	"encoding/binary"
	"image"
	"image/color"
	"image/png"
	"log"
	"math"
	"os"
)

type disc struct {
	x, y, r float64
	colour  color.NRGBA
}

var (
	blue  = color.NRGBA{0x1F, 0x5E, 0xFF, 255}
	discs = []disc{{37.8, 65.4, 8.5, color.NRGBA{0x74, 0x9B, 0xFF, 255}}, {47.6, 58.5, 15.3, blue}, {47.6, 58.5, 12.5, color.NRGBA{0xBC, 0xCF, 0xFF, 255}},
		{62, 48.4, 19.3, blue}, {62, 48.4, 16.5, color.NRGBA{255, 255, 255, 255}}}
)

// at is the colour of a point, in the 72 units that the icon is wide. Windows's icons fill their square, unlike the Mac's.
func at(x, y float64) color.NRGBA {
	const radius = 15
	dx, dy := math.Max(math.Abs(x-36)-(36-radius), 0), math.Max(math.Abs(y-36)-(36-radius), 0)
	if math.Hypot(dx, dy) > radius {
		return color.NRGBA{}
	}
	c := blue
	for _, d := range discs {
		if math.Hypot(x+18-d.x, y+18-d.y) <= d.r {
			c = d.colour
		}
	}
	return c
}

func draw(size int) []byte {
	const fine = 8
	p := image.NewNRGBA(image.Rect(0, 0, size, size))
	for y := range size {
		for x := range size {
			var r, g, b, a int
			for i := range fine * fine {
				c := at((float64(x)+(float64(i%fine)+.5)/fine)*72/float64(size), (float64(y)+(float64(i/fine)+.5)/fine)*72/float64(size))
				r, g, b, a = r+int(c.R)*int(c.A)/255, g+int(c.G)*int(c.A)/255, b+int(c.B)*int(c.A)/255, a+int(c.A)
			}
			if a > 0 {
				p.SetNRGBA(x, y, color.NRGBA{uint8(r * 255 / a), uint8(g * 255 / a), uint8(b * 255 / a), uint8(a / fine / fine)})
			}
		}
	}
	var out bytes.Buffer
	if err := png.Encode(&out, p); err != nil {
		log.Fatal(err)
	}
	return out.Bytes()
}

func main() {
	sizes := []int{16, 20, 24, 32, 40, 48, 64, 128, 256}
	head := binary.LittleEndian.AppendUint16([]byte{0, 0, 1, 0}, uint16(len(sizes)))
	var pictures []byte
	for _, s := range sizes {
		b := draw(s)
		head = append(head, byte(s), byte(s), 0, 0, 1, 0, 32, 0)
		head = binary.LittleEndian.AppendUint32(head, uint32(len(b)))
		head = binary.LittleEndian.AppendUint32(head, uint32(6+16*len(sizes)+len(pictures)))
		pictures = append(pictures, b...)
	}
	if err := os.WriteFile(os.Args[1], append(head, pictures...), 0o644); err != nil {
		log.Fatal(err)
	}
}
