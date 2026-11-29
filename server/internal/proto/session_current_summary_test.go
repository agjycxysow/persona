package proto

import (
	"bytes"
	"encoding/json"
	"fmt"
	"strings"
	"sync"
	"testing"
	"unicode/utf8"
	"unsafe"
)

func TestSessionCurrentSummary(t *testing.T) {
	under80 := strings.Repeat("a", currentSummaryMax-1)
	exact80 := strings.Repeat("a", currentSummaryMax)
	emoji80 := strings.Repeat("😀", currentSummaryMax)
	emoji81 := strings.Repeat("😀", currentSummaryMax+1)
	for _, tc := range []struct {
		name     string
		state    string
		activity string
		lastText string
		want     string
	}{
		{name: "non-working", state: StateIdle, activity: "running tests", lastText: "last words"},
		{name: "working empty", state: StateWorking},
		{name: "activity preferred", state: StateWorking, activity: "running tests", lastText: "last words", want: "running tests"},
		{name: "last text fallback", state: StateWorking, lastText: "writing the summary", want: "writing the summary"},
		{name: "blank activity falls back", state: StateWorking, activity: " \t\n ", lastText: "last words", want: "last words"},
		{name: "trim and fold whitespace", state: StateWorking, activity: "\n\t running  tests\r\nnow \u00a0 ",
			want: "running tests now"},
		{name: "Chinese", state: StateWorking, activity: "  正在  运行测试  ", want: "正在 运行测试"},
		{name: "mixed UTF-8 and Emoji", state: StateWorking, activity: "修复 wire\n测试 😀 边界", want: "修复 wire 测试 😀 边界"},
		{name: "invalid UTF-8", state: StateWorking, activity: "bad \xff\n text", want: "bad � text"},
		{name: "under 80 ASCII", state: StateWorking, activity: under80, want: under80},
		{name: "exact 80 ASCII", state: StateWorking, activity: exact80, want: exact80},
		{name: "over 80 ASCII", state: StateWorking, activity: exact80 + "b",
			want: strings.Repeat("a", currentSummaryMax-1) + "…"},
		{name: "exact 80 Emoji", state: StateWorking, activity: emoji80, want: emoji80},
		{name: "over 80 Emoji", state: StateWorking, activity: emoji81,
			want: strings.Repeat("😀", currentSummaryMax-1) + "…"},
		{name: "space at clip", state: StateWorking, activity: strings.Repeat("a", currentSummaryMax-1) + " b",
			want: strings.Repeat("a", currentSummaryMax-1) + "…"},
	} {
		t.Run(tc.name, func(t *testing.T) {
			s := Session{State: tc.state, Activity: tc.activity, LastText: tc.lastText}
			got := currentSummary(&s)
			if got != tc.want {
				t.Fatalf("currentSummary() = %q, want %q", got, tc.want)
			}
			if !utf8.ValidString(got) {
				t.Fatalf("currentSummary() is not valid UTF-8: %q", got)
			}
			if n := utf8.RuneCountInString(got); n > currentSummaryMax {
				t.Fatalf("currentSummary() has %d code points: %q", n, got)
			}
		})
	}
}

func TestSessionCurrentSummaryWire(t *testing.T) {
	s := Session{
		MachineID: "box",
		SessionID: "s1",
		State:     StateWorking,
		Activity:  " \n running <tests> & \"checks\"  ",
		LastText:  "fallback",
	}
	checkWire(t, "a working session with activity", s)

	raw, ok := appendSession(make([]byte, 0, 2048), &s)
	if !ok {
		t.Fatal("not written by hand")
	}
	var fields map[string]json.RawMessage
	if err := json.Unmarshal(raw, &fields); err != nil {
		t.Fatal(err)
	}
	var summary string
	if err := json.Unmarshal(fields["current_summary"], &summary); err != nil {
		t.Fatalf("current_summary: %v in %s", err, raw)
	}
	if want := "running <tests> & \"checks\""; summary != want {
		t.Fatalf("current_summary = %q, want %q", summary, want)
	}
	wantWire := append([]byte(nil), fields["current_summary"]...)

	var decoded Session
	if err := json.Unmarshal(raw, &decoded); err != nil {
		t.Fatal(err)
	}
	again, err := json.Marshal(decoded)
	if err != nil {
		t.Fatal(err)
	}
	fields = nil
	if err := json.Unmarshal(again, &fields); err != nil {
		t.Fatal(err)
	}
	if got := fields["current_summary"]; !bytes.Equal(got, wantWire) {
		t.Fatalf("decoded row re-encoded current_summary as %s, want %s", got, wantWire)
	}

	legacy, err := json.Marshal([]Session{s})
	if err != nil {
		t.Fatal(err)
	}
	var list []map[string]json.RawMessage
	if err := json.Unmarshal(legacy, &list); err != nil {
		t.Fatal(err)
	}
	if len(list) != 1 || len(list[0]["current_summary"]) == 0 {
		t.Fatalf("legacy list lost current_summary: %s", legacy)
	}

	s.State = StateIdle
	raw, err = json.Marshal(s)
	if err != nil {
		t.Fatal(err)
	}
	fields = nil
	if err := json.Unmarshal(raw, &fields); err != nil {
		t.Fatal(err)
	}
	if _, ok := fields["current_summary"]; ok {
		t.Fatalf("a non-working row carries current_summary: %s", raw)
	}
}

func TestSessionCurrentSummaryKeepsSessionBaselines(t *testing.T) {
	if got := unsafe.Sizeof(Session{}); got != 1528 {
		t.Fatalf("Session is %d bytes; current_summary must stay out of the row's storage (baseline 1528)", got)
	}
	rows := make([]Session, 150)
	for i := range rows {
		rows[i] = Session{State: StateWorking, Activity: strings.Repeat("😀", currentSummaryMax+1)}
	}
	var out bytes.Buffer
	out.Grow(512 << 10)
	enc := json.NewEncoder(&out)
	if n := testing.AllocsPerRun(20, func() {
		out.Reset()
		for i := range rows {
			if err := enc.Encode(&rows[i]); err != nil {
				panic("encode failed")
			}
		}
	}); n != 0 && !raceEnabled {
		t.Fatalf("encoding 150 current_summary rows allocates %v times", n)
	}
	raw, err := json.Marshal(rows)
	if err != nil {
		t.Fatal(err)
	}

	var decoded []Session
	if n := testing.AllocsPerRun(20, func() {
		decoded = decoded[:0]
		if err := json.Unmarshal(raw, &decoded); err != nil || len(decoded) != len(rows) {
			panic("decode failed")
		}
	}); n > 366 && !raceEnabled {
		t.Fatalf("decoding 150 current_summary rows allocates %v times", n)
	}
}

func TestSessionCurrentSummaryConcurrentReaders(t *testing.T) {
	s := Session{
		MachineID: "box",
		SessionID: "s1",
		State:     StateWorking,
		Activity:  strings.Repeat("😀", currentSummaryMax+1),
	}
	var wg sync.WaitGroup
	errs := make(chan error, 16)
	for n := range 16 {
		wg.Add(1)
		go func() {
			defer wg.Done()
			for range 20 {
				var raw []byte
				var err error
				if n%2 == 0 {
					raw, err = json.Marshal(&s)
				} else {
					var buf bytes.Buffer
					err = json.NewEncoder(&buf).Encode(&s)
					raw = buf.Bytes()
				}
				if err != nil {
					errs <- err
					return
				}
				var decoded map[string]json.RawMessage
				if err := json.Unmarshal(raw, &decoded); err != nil {
					errs <- err
					return
				}
				var summary string
				if err := json.Unmarshal(decoded["current_summary"], &summary); err != nil {
					errs <- err
					return
				}
				if want := strings.Repeat("😀", currentSummaryMax-1) + "…"; summary != want {
					errs <- fmt.Errorf("current_summary = %q", summary)
					return
				}
			}
		}()
	}
	wg.Wait()
	close(errs)
	for err := range errs {
		t.Error(err)
	}
}
