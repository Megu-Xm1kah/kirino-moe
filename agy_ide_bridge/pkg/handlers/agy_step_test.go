package handlers

import (
	"bufio"
	"bytes"
	"encoding/binary"
	"io"
	"net"
	"net/http"
	"net/http/httptest"
	"testing"

	"gemini-server/pkg/hub"
)

// stepsReply is a GetCascadeTrajectoryStepsResponse whose steps are the given bytes (field 1 each), with an unknown
// varint field in between as a real reply may have.
func stepsReply(steps ...string) []byte {
	var b []byte
	for i, s := range steps {
		b = binary.AppendUvarint(b, 1<<3|2)
		b = binary.AppendUvarint(b, uint64(len(s)))
		b = append(b, s...)
		if i == 0 {
			b = binary.AppendUvarint(b, 9<<3|0)
			b = binary.AppendUvarint(b, 300)
		}
	}
	return b
}

// stepsOf reads the steps back out of a reply.
func stepsOf(t *testing.T, b []byte) []string {
	t.Helper()
	var out []string
	r := bufio.NewReader(bytes.NewReader(b))
	for {
		key, err := binary.ReadUvarint(r)
		if err == io.EOF {
			return out
		}
		if err != nil || key != 1<<3|2 {
			t.Fatalf("bad reply: key %d err %v", key, err)
		}
		n, _ := binary.ReadUvarint(r)
		s := make([]byte, n)
		if _, err := io.ReadFull(r, s); err != nil {
			t.Fatal(err)
		}
		out = append(out, string(s))
	}
}

func TestPickAgyStepsKeepsTheFirstAndTheIndexedStep(t *testing.T) {
	reply := stepsReply("s0", "s1", "s2", "s3", "s4")
	cases := []struct {
		index int
		want  []string
	}{
		{0, []string{"s0"}},
		{2, []string{"s0", "s2"}},
		{9, []string{"s0"}}, // past the end: the first only
	}
	for _, c := range cases {
		out, err := pickAgySteps(bufio.NewReader(bytes.NewReader(reply)), c.index)
		if err != nil {
			t.Fatalf("index %d: %v", c.index, err)
		}
		if got := stepsOf(t, out); len(got) != len(c.want) || got[0] != c.want[0] || (len(got) > 1 && got[1] != c.want[1]) {
			t.Fatalf("index %d: got %v want %v", c.index, got, c.want)
		}
	}
	if out, err := pickAgySteps(bufio.NewReader(bytes.NewReader(nil)), 3); err != nil || len(out) != 0 {
		t.Fatalf("an empty reply: %v %v", out, err)
	}
}

func TestAgyStepsRequestEncoding(t *testing.T) {
	b := agyStepsRequest("abc", 300)
	want := []byte{0x0a, 3, 'a', 'b', 'c', 0x10, 0xac, 0x02}
	if !bytes.Equal(b, want) {
		t.Fatalf("got % x want % x", b, want)
	}
	if b := agyStepsRequest("abc", 0); !bytes.Equal(b, want[:5]) {
		t.Fatalf("offset 0 is left out: % x", b)
	}
}

func TestAgyStepHandlerSendsOnlyTheAskedStep(t *testing.T) {
	var gotBody []byte
	fakeHub := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Path != agyStepsMethod {
			w.WriteHeader(http.StatusNotFound)
			return
		}
		gotBody, _ = io.ReadAll(r.Body)
		w.Header().Set("Content-Type", "application/proto")
		// a hub that ignored the offset: every step from the start
		_, _ = w.Write(stepsReply("first", "second", "third", "fourth"))
	}))
	defer fakeHub.Close()
	_, port, _ := net.SplitHostPort(fakeHub.Listener.Addr().String())
	h := &Handler{HubManager: &hub.HubManager{HubPort: port}}

	rec := httptest.NewRecorder()
	h.AgyStepHandler(rec, httptest.NewRequest(http.MethodGet, "/api/agy/step?cascade=abc&index=2", nil))
	if rec.Code != http.StatusOK {
		t.Fatalf("status %d: %s", rec.Code, rec.Body.String())
	}
	if !bytes.Equal(gotBody, agyStepsRequest("abc", 2)) {
		t.Fatalf("hub request % x", gotBody)
	}
	if got := stepsOf(t, rec.Body.Bytes()); len(got) != 2 || got[0] != "first" || got[1] != "third" {
		t.Fatalf("sent %v", got)
	}

	rec = httptest.NewRecorder()
	h.AgyStepHandler(rec, httptest.NewRequest(http.MethodGet, "/api/agy/step?cascade=&index=2", nil))
	if rec.Code != http.StatusBadRequest {
		t.Fatalf("no cascade: status %d", rec.Code)
	}
}
