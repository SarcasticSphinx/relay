//go:build windows

package main

import (
	"bytes"
	"image/png"
	"os"
	"path/filepath"
	"strings"
	"testing"

	"golang.org/x/sys/windows"
)

func TestShell(t *testing.T) {
	const me = `C:\Program Files\Relay\Relay.exe`
	allow := `v2.33|Action=Allow|Active=TRUE|Dir=In|Protocol=6|App=` + me + `|Name=Relay|`
	private := `v2.33|Action=Allow|Active=TRUE|Dir=In|Protocol=6|Profile=Private|App=` + strings.ToUpper(me) + `|Name=Relay|`
	block := `v2.33|Action=Block|Active=TRUE|Dir=In|Protocol=6|Profile=Public|App=` + me + `|Name=Relay|`
	off := strings.Replace(allow, "Active=TRUE", "Active=FALSE", 1)
	other := strings.Replace(allow, "Relay.exe", "Other.exe", 1)
	udp := strings.Replace(allow, "Protocol=6", "Protocol=17", 1)
	for _, c := range []struct {
		what    string
		rules   []string
		network string
		want    bool
	}{
		{"no rule at all", nil, "Public", false}, {"a rule for every network", []string{other, allow}, "Public", true},
		{"only for private networks, in a public one", []string{private}, "Public", false}, {"in a private one", []string{private}, "Private", true},
		{"forbidden once and allowed once", []string{allow, block}, "Public", false}, {"forbidden somewhere else", []string{allow, block}, "Private", true},
		{"a rule that is off, for another program or for UDP", []string{off, other, udp}, "Public", false},
	} {
		check(t, "firewall: "+c.what, allowed(c.rules, me, c.network) == c.want)
	}
	check(t, "firewall: a no is found in every network, and only a no", forbidden([]string{allow, block}, me) && !forbidden([]string{allow, other}, me) && !forbidden(nil, me))
	check(t, "the kind of network is known", len(networkKinds()) > 0 || len(localAddresses()) == 0)
	check(t, "the own path is long", !strings.Contains(ownPath(), "~"))

	buffer := func(s string) []uint16 {
		var b []uint16
		for _, p := range strings.Split(s, "|") {
			b = append(b, windows.StringToUTF16(p)...)
		}
		return append(b, 0, 0)
	}
	one := chosenFiles(buffer(`C:\a b\c.txt`))
	check(t, "one chosen file", len(one) == 1 && one[0] == `C:\a b\c.txt`)
	two := chosenFiles(buffer(`C:\a b|c.txt|é.txt`))
	check(t, "several chosen files", len(two) == 2 && two[0] == `C:\a b\c.txt` && two[1] == `C:\a b\é.txt`)
	check(t, "none chosen", len(chosenFiles(make([]uint16, 8))) == 0)

	picture := filepath.Join(t.TempDir(), "a.png")
	var b bytes.Buffer
	png.Encode(&b, gradient(300, 200))
	os.WriteFile(picture, b.Bytes(), 0o600)
	address, thumbnail := filePicture(picture)
	check(t, "a picture has a thumbnail", thumbnail && strings.HasPrefix(address, "data:image/png;base64,"))
	text := filepath.Join(t.TempDir(), "a.zip")
	os.WriteFile(text, []byte("x"), 0o600)
	address, thumbnail = filePicture(text)
	check(t, "another file has an icon", !thumbnail && len(address) > 100)
	address, _ = filePicture(filepath.Join(t.TempDir(), "gone"))
	check(t, "a missing file has nothing", address == "")

	icon := logoIcon(16, true, 1)
	check(t, "the icon has the right size", len(icon) == 40+16*16*4+16*4)
	check(t, "the icon isn't empty", bytes.Count(icon[40:40+16*16*4], []byte{255}) > 300)
}

// The program has copies of the guide built in, because Go can't reach files outside its folder.
func TestGuide(t *testing.T) {
	for name, built := range map[string]string{"steps.txt": guideSteps, "scenes.txt": guideScenes} {
		b, err := os.ReadFile("../guide/" + name)
		plain := func(s string) string { return strings.ReplaceAll(s, "\r\n", "\n") }
		check(t, name+" is the same as in guide", err == nil && plain(string(b)) == plain(built))
	}
	for _, l := range strings.Split(guideSteps, "\n") {
		if p := strings.Split(strings.TrimSpace(l), "|"); p[0] == "windows" {
			check(t, "step with a drawing: "+p[1], len(p) == 4 && strings.Contains(guideScenes, "scene "+p[1]+"\n"))
		}
	}
}
