package hub

import (
	"context"
	"encoding/json"
	"errors"
	"testing"
	"testing/synctest"
	"time"

	"github.com/nwverse/persona/server/internal/bus"
	"github.com/nwverse/persona/server/internal/devicewire"
	"github.com/nwverse/persona/server/internal/rpc"
)

// TestBusReadCallCancelPropagatesToManager proves that cancelling a client read-only query
// (e.g. session.items / git.status) routes over devices.read_call and cancels the remote
// manager handler immediately (#18578 PR-3).
func TestBusReadCallCancelPropagatesToManager(t *testing.T) {
	synctest.Test(t, func(t *testing.T) {
		h := newTestHub(t)
		started, cancelled := make(chan struct{}), make(chan struct{})
		playManager(t, h, func(ctx context.Context, method string, params json.RawMessage) (any, error) {
			if method != devicewire.MethodReadCall {
				return map[string]any{}, nil
			}
			close(started)
			<-ctx.Done()
			close(cancelled)
			return nil, ctx.Err()
		})
		h.devices.mu.Lock()
		h.devices.upOpen = map[string]bool{devicesOwner: true}
		h.devices.mu.Unlock()

		ctx, cancel := context.WithCancel(context.Background())
		defer cancel()
		done := make(chan error, 1)
		go func() {
			done <- (&busNode{h: h, id: "m1"}).Call(ctx, "session.items", json.RawMessage(`{"session_id":"s1"}`), nil)
		}()
		select {
		case <-started:
		case err := <-done:
			t.Fatalf("session.items ended before reaching manager: %v", err)
		case <-time.After(time.Second):
			t.Fatal("manager did not receive devices.read_call")
		}
		cancel()
		select {
		case <-cancelled:
		case <-time.After(time.Second):
			t.Fatal("manager's devices.read_call handler was not cancelled")
		}
		select {
		case err := <-done:
			if !errors.Is(err, context.Canceled) {
				t.Fatalf("cancelled read_call returned %v, want context.Canceled", err)
			}
		case <-time.After(time.Second):
			t.Fatal("caller did not stop waiting")
		}
	})
}

// TestBusReadCallFallsBackForOldManager proves backward compatibility when an unupgraded
// manager rejects devices.read_call with CodeUnknownMethod.
func TestBusReadCallFallsBackForOldManager(t *testing.T) {
	synctest.Test(t, func(t *testing.T) {
		h := newTestHub(t)
		calls := make(chan string, 2)
		playManager(t, h, func(_ context.Context, method string, _ json.RawMessage) (any, error) {
			if method != devicewire.MethodReadCall && method != devicewire.MethodCall {
				return map[string]any{}, nil
			}
			calls <- method
			if method == devicewire.MethodReadCall {
				return nil, &rpc.Error{Code: bus.CodeUnknownMethod, Message: "unknown method devices.read_call"}
			}
			return map[string]any{"items": []any{}}, nil
		})
		h.devices.mu.Lock()
		h.devices.upOpen = map[string]bool{devicesOwner: true}
		h.devices.mu.Unlock()

		var out map[string]any
		if err := (&busNode{h: h, id: "m1"}).Call(context.Background(), "git.status", map[string]any{}, &out); err != nil {
			t.Fatalf("fallback Call failed: %v", err)
		}
		if len(calls) != 2 || <-calls != devicewire.MethodReadCall || <-calls != devicewire.MethodCall {
			t.Fatal("expected devices.read_call followed by devices.call fallback on old manager")
		}
	})
}
