// Package logpipe reads subprocess logs. Never use it for protocol frames.
package logpipe

import (
	"bufio"
	"bytes"
	"io"
)

const maxLine = 1 << 20

// NewScanner follows ScanLines but skips records larger than 1 MiB.
func NewScanner(r io.Reader) *bufio.Scanner {
	return newScanner(r, false)
}

// NewProgressScanner also treats carriage returns as record boundaries.
func NewProgressScanner(r io.Reader) *bufio.Scanner {
	return newScanner(r, true)
}

func newScanner(r io.Reader, progress bool) *bufio.Scanner {
	sc := bufio.NewScanner(r)
	// Leave room for CRLF after an exact-limit line.
	const capacity = maxLine + 2
	sc.Buffer(make([]byte, 64<<10), capacity)
	discarding := false
	searched := 0
	sc.Split(func(data []byte, eof bool) (int, []byte, error) {
		var i int
		if progress {
			i = bytes.IndexAny(data[searched:], "\r\n")
		} else {
			i = bytes.IndexByte(data[searched:], '\n')
		}
		if i < 0 && !eof {
			if discarding || len(data) == capacity {
				// Advance before Scanner hits its size limit. Never emit a
				// suffix as a fresh log line (e.g. a hub auth URL).
				discarding = true
				searched = 0
				return len(data), nil, nil
			}
			searched = len(data)
			return 0, nil, nil
		}
		end, advance := len(data), len(data)
		if i >= 0 {
			end = searched + i
			advance = end + 1
		}
		searched = 0
		line := bytes.TrimSuffix(data[:end], []byte{'\r'})
		if discarding || len(line) > maxLine || advance == 0 {
			discarding = false
			return advance, nil, nil
		}
		return advance, line, nil
	})
	return sc
}
