package main

const maxMessage = 1 << 20

// split cuts a message into Bluetooth-sized packets: one byte (1 = first, 2 = last), then data.
func split(message []byte, size int) [][]byte {
	room := max(1, size-1)
	var out [][]byte
	for at := 0; ; {
		n := min(room, len(message)-at)
		var flags byte
		if at == 0 {
			flags = 1
		}
		if at+n >= len(message) {
			flags |= 2
		}
		out = append(out, join([]byte{flags}, message[at:at+n]))
		if at += n; at >= len(message) {
			return out
		}
	}
}

// joiner puts packets together again.
type joiner struct {
	buffer []byte
	open   bool
}

// add returns a whole message once its last packet is there, otherwise nil.
func (j *joiner) add(p []byte) []byte {
	if len(p) == 0 {
		return nil
	}
	if p[0]&1 != 0 {
		j.buffer, j.open = nil, true
	}
	if !j.open {
		return nil
	}
	if len(j.buffer)+len(p)-1 > maxMessage {
		*j = joiner{}
		return nil
	}
	j.buffer = append(j.buffer, p[1:]...)
	if p[0]&2 == 0 {
		return nil
	}
	whole := j.buffer
	*j = joiner{}
	return whole
}
