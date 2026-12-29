package logpipe

import (
	"bufio"
	"slices"
	"strings"
	"testing"
	"testing/iotest"
)

func TestLogLines(t *testing.T) {
	limit := strings.Repeat("x", maxLine)
	huge := strings.Repeat(limit, 3) + "suffix"
	for _, tc := range []struct {
		name string
		sc   *bufio.Scanner
		want []string
	}{
		{"normal", NewScanner(iotest.OneByteReader(strings.NewReader("a\r\n\nb\rc\nlast\r"))), []string{"a", "", "b\rc", "last"}},
		{"boundary", NewScanner(strings.NewReader(limit + "\r\n" + limit + "x\nend")), []string{limit, "end"}},
		{"resume", NewScanner(strings.NewReader("before\n" + huge + "\n" + huge + "\nafter\n" + huge)), []string{"before", "after"}},
		{"progress", NewProgressScanner(strings.NewReader("a\r" + huge + "\rb\nc")), []string{"a", "b", "c"}},
	} {
		t.Run(tc.name, func(t *testing.T) {
			var got []string
			for tc.sc.Scan() {
				got = append(got, tc.sc.Text())
			}
			if err := tc.sc.Err(); err != nil {
				t.Fatal(err)
			}
			if !slices.Equal(got, tc.want) {
				t.Fatalf("unexpected records (got %d, want %d)", len(got), len(tc.want))
			}
		})
	}
}
