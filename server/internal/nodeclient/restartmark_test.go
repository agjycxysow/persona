package nodeclient

import (
	"context"
	"errors"
	"fmt"
	"os"
	"sync/atomic"
	"testing"
	"time"
)

func quickRestartRetries(t *testing.T) {
	t.Helper()
	t.Setenv("PERSONA_HOME", t.TempDir()) // the mark beside a socket of its own
	wait, retry, ttl := RestartRetryWait, RestartRetry, RestartMarkTTL
	RestartRetryWait, RestartRetry, RestartMarkTTL = time.Second, 10*time.Millisecond, 30*time.Second
	t.Cleanup(func() { RestartRetryWait, RestartRetry, RestartMarkTTL = wait, retry, ttl; ClearRestartMark() })
}

// noNodeFor is a Dialer that finds no node for its first n dials, then answers ok.
func noNodeFor(n int32, dials *atomic.Int32) Dialer {
	return func(context.Context, any) ([]byte, error) {
		if dials.Add(1) <= n {
			return nil, fmt.Errorf("%w: refused", ErrNoNode)
		}
		return []byte(`{"ok":true}` + "\n"), nil
	}
}

// A hook whose first dial finds no node while the node is restarting as a new process (a fresh mark, Windows) waits
// for it instead of handing its dialog back to the terminal.
func TestFirstDialWaitsThroughAMarkedRestart(t *testing.T) {
	quickRestartRetries(t)
	if err := WriteRestartMark(time.Now()); err != nil {
		t.Fatal(err)
	}
	var dials atomic.Int32
	line, err := DialResumable(context.Background(), noNodeFor(5, &dials), Request{Kind: "hook"})
	if err != nil || string(line) != `{"ok":true}`+"\n" {
		t.Fatalf("got %q, %v", line, err)
	}
	if dials.Load() != 6 {
		t.Errorf("dials %d", dials.Load())
	}
}

// Without a mark, or with an old one, nothing changes: one dial, and no node is no node.
func TestFirstDialWithoutAFreshMarkIsOneDial(t *testing.T) {
	quickRestartRetries(t)
	for name, mark := range map[string]func(){
		"no mark": ClearRestartMark,
		"old mark": func() {
			if err := WriteRestartMark(time.Now()); err != nil {
				t.Fatal(err)
			}
			old := time.Now().Add(-2 * RestartMarkTTL)
			if err := os.Chtimes(RestartMarkPath(), old, old); err != nil {
				t.Fatal(err)
			}
		},
	} {
		mark()
		var dials atomic.Int32
		if _, err := DialResumable(context.Background(), noNodeFor(100, &dials), Request{Kind: "hook"}); !errors.Is(err, ErrNoNode) {
			t.Errorf("%s: err %v", name, err)
		}
		if dials.Load() != 1 {
			t.Errorf("%s: dials %d", name, dials.Load())
		}
	}
}

// The wait is bounded: a node that never comes back costs a hook RestartRetryWait, then it is no node as before.
func TestMarkedRestartWaitIsBounded(t *testing.T) {
	quickRestartRetries(t)
	RestartRetryWait = 100 * time.Millisecond
	if err := WriteRestartMark(time.Now()); err != nil {
		t.Fatal(err)
	}
	var dials atomic.Int32
	start := time.Now()
	_, err := DialResumable(context.Background(), noNodeFor(1000, &dials), Request{Kind: "hook"})
	if !errors.Is(err, ErrNoNode) {
		t.Fatalf("err %v", err)
	}
	if took := time.Since(start); took > time.Second {
		t.Errorf("waited %v", took)
	}
	if dials.Load() < 2 {
		t.Errorf("dials %d: never retried", dials.Load())
	}
}

// The node clearing its mark (it listens again) ends the wait at once, after one more look.
func TestClearedMarkEndsTheWait(t *testing.T) {
	quickRestartRetries(t)
	RestartRetryWait = 10 * time.Second
	if err := WriteRestartMark(time.Now()); err != nil {
		t.Fatal(err)
	}
	var dials atomic.Int32
	dial := func(ctx context.Context, req any) ([]byte, error) {
		if dials.Add(1) == 3 {
			ClearRestartMark() // the node came back but this request finds it away (standby)
		}
		return nil, fmt.Errorf("%w: away", ErrNoNode)
	}
	start := time.Now()
	if _, err := DialResumable(context.Background(), dial, Request{Kind: "hook"}); !errors.Is(err, ErrNoNode) {
		t.Fatalf("err %v", err)
	}
	if time.Since(start) > 2*time.Second || dials.Load() != 4 {
		t.Errorf("took %v, dials %d", time.Since(start), dials.Load())
	}
}

func TestRestartMarkFreshness(t *testing.T) {
	quickRestartRetries(t)
	ClearRestartMark()
	if RestartMarkFresh(time.Now()) {
		t.Fatal("fresh without a mark")
	}
	if err := WriteRestartMark(time.Now()); err != nil {
		t.Fatal(err)
	}
	if !RestartMarkFresh(time.Now()) || RestartMarkFresh(time.Now().Add(2*RestartMarkTTL)) {
		t.Fatal("freshness")
	}
	if fi, err := os.Stat(RestartMarkPath()); err != nil || fi.Mode().Perm() != 0o600 {
		t.Fatalf("mark %v %v", fi, err)
	}
}
