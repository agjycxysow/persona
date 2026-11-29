package node

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"io"
	"reflect"
	"sync/atomic"
	"testing"
	"time"

	"github.com/nwverse/persona/sdk/go/wire"
	"github.com/nwverse/persona/server/internal/proto"
	"github.com/nwverse/persona/server/internal/rpc"
	"github.com/nwverse/persona/server/internal/transcript"
)

func legacyRuntimeItemsPipeline(n *Node, sessionID string, raw json.RawMessage, p runtimeCallParams) json.RawMessage {
	out := n.echoedRaw(sessionID, raw, "items")
	allowBind := p.BeforeSeq == 0 && p.ThroughSeq == 0
	out = n.toolViews.attachRaw(sessionID, out, "items", allowBind)
	out = n.ttft.annotateRaw(sessionID, out, "items", allowBind)
	if !p.FoldWork || p.AfterSeq != nil || p.ThroughSeq > 0 {
		return out
	}
	var page map[string]json.RawMessage
	if json.Unmarshal(out, &page) != nil {
		return out
	}
	var items []proto.Item
	if json.Unmarshal(page["items"], &items) != nil {
		return out
	}
	if p.BeforeSeq == 0 {
		items = transcript.FoldWorkLatest(items)
	} else {
		items = transcript.FoldWork(items)
	}
	folded, _ := json.Marshal(nonNil(items))
	page["items"] = folded
	encoded, err := json.Marshal(page)
	if err != nil {
		return out
	}
	return encoded
}

func newEquivalenceNode(sessionID string, t0 time.Time) *Node {
	n := &Node{}
	n.echoes.expect(echoRecord{
		SessionID:   sessionID,
		ClientMsgID: "cmsg-1",
		Text:        "hello runtime",
		SentAt:      t0,
		AfterSeq:    0,
		Source:      nil,
	})
	n.toolViews.record(sessionID, "maps_route", []wire.View{testMapView("v-1", "Route")})
	n.ttft.arm(sessionID, t0, "p-1")
	n.ttft.firstToken(sessionID, t0.Add(220*time.Millisecond), "p-1")
	return n
}

func decodePayloadForCompare(t *testing.T, raw json.RawMessage) (map[string]json.RawMessage, []proto.Item) {
	t.Helper()
	var page map[string]json.RawMessage
	if err := json.Unmarshal(raw, &page); err != nil {
		t.Fatalf("unmarshal page %s: %v", string(raw), err)
	}
	var items []proto.Item
	if err := json.Unmarshal(page["items"], &items); err != nil {
		t.Fatalf("unmarshal items %s: %v", string(page["items"]), err)
	}
	return page, items
}

func TestProcessRuntimeItemsPayloadSinglePassEquivalence(t *testing.T) {
	const sid = "rt-singlepass-1"
	// Relative to now: the echo log matches a send for only echoWithin (2 h) of wall-clock time, so a fixed date
	// stopped echoing client_msg_id two hours after it.
	t0 := time.Now().UTC().Truncate(time.Second)

	sampleItems := []proto.Item{
		{
			ID:   "u#1",
			Seq:  1,
			TS:   t0.Add(10 * time.Millisecond),
			Role: "user",
			Kind: proto.KindText,
			Text: "hello runtime",
		},
		{
			ID:   "a#1",
			Seq:  2,
			TS:   t0.Add(250 * time.Millisecond),
			Role: "assistant",
			Kind: proto.KindThinking,
			Text: "planning route",
		},
		{
			ID:        "a#2",
			Seq:       3,
			TS:        t0.Add(300 * time.Millisecond),
			Role:      "assistant",
			Kind:      proto.KindToolUse,
			ToolName:  "mcp__persona__maps_route",
			ToolUseID: "tu-1",
			ToolInput: json.RawMessage(`{"dest":"home"}`),
		},
		{
			ID:        "a#3",
			Seq:       4,
			TS:        t0.Add(400 * time.Millisecond),
			Role:      "assistant",
			Kind:      proto.KindToolResult,
			ToolName:  "mcp__persona__maps_route",
			ToolUseID: "tu-1",
			Text:      "12.4 km",
		},
		{
			ID:   "a#4",
			Seq:  5,
			TS:   t0.Add(500 * time.Millisecond),
			Role: "assistant",
			Kind: proto.KindText,
			Text: "Here is your route.",
		},
	}
	itemsJSON, err := json.Marshal(sampleItems)
	if err != nil {
		t.Fatal(err)
	}
	rawPayload := json.RawMessage(`{"session_id":"rt-singlepass-1","has_more":true,"next_before_seq":1,"extra":{"nested":42,"keep":"yes"},"items":` + string(itemsJSON) + `}`)

	afterZero := 0
	cases := []struct {
		name string
		p    runtimeCallParams
	}{
		{name: "latest_folded", p: runtimeCallParams{SessionID: sid, FoldWork: true, BeforeSeq: 0}},
		{name: "history_folded", p: runtimeCallParams{SessionID: sid, FoldWork: true, BeforeSeq: 50}},
		{name: "latest_unfolded", p: runtimeCallParams{SessionID: sid, FoldWork: false, BeforeSeq: 0}},
		{name: "after_seq_disables_fold", p: runtimeCallParams{SessionID: sid, FoldWork: true, AfterSeq: &afterZero}},
		{name: "through_seq_disables_fold_and_bind", p: runtimeCallParams{SessionID: sid, FoldWork: true, ThroughSeq: 5}},
	}

	for _, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			legacyNode := newEquivalenceNode(sid, t0)
			singleNode := newEquivalenceNode(sid, t0)

			wantRaw := legacyRuntimeItemsPipeline(legacyNode, sid, rawPayload, tc.p)
			gotRaw := singleNode.processRuntimeItemsPayload(sid, rawPayload, tc.p)

			wantPage, wantItems := decodePayloadForCompare(t, wantRaw)
			gotPage, gotItems := decodePayloadForCompare(t, gotRaw)

			if len(wantPage) != len(gotPage) {
				t.Fatalf("top-level key count mismatch: got %d want %d", len(gotPage), len(wantPage))
			}
			for k, wv := range wantPage {
				if k == "items" {
					continue
				}
				gv, ok := gotPage[k]
				if !ok {
					t.Fatalf("missing top-level key %q", k)
				}
				var wObj, gObj any
				if err := json.Unmarshal(wv, &wObj); err != nil {
					t.Fatalf("unmarshal want[%q]: %v", k, err)
				}
				if err := json.Unmarshal(gv, &gObj); err != nil {
					t.Fatalf("unmarshal got[%q]: %v", k, err)
				}
				if !reflect.DeepEqual(wObj, gObj) {
					t.Fatalf("top-level field %q mismatch: got %s want %s", k, string(gv), string(wv))
				}
			}
			if !reflect.DeepEqual(wantItems, gotItems) {
				t.Fatalf("items mismatch:\n got: %+v\nwant: %+v", gotItems, wantItems)
			}
		})
	}

	// Verify all three annotations actually fired on latest_unfolded.
	checkNode := newEquivalenceNode(sid, t0)
	gotUnfolded := checkNode.processRuntimeItemsPayload(sid, rawPayload, runtimeCallParams{SessionID: sid, FoldWork: false})
	_, items := decodePayloadForCompare(t, gotUnfolded)
	if items[0].ClientMsgID != "cmsg-1" {
		t.Fatalf("expected echoed client_msg_id cmsg-1, got %q", items[0].ClientMsgID)
	}
	if items[1].TTFTMS == nil || *items[1].TTFTMS != 220 {
		t.Fatalf("expected ttft_ms 220 on first assistant item, got %v", items[1].TTFTMS)
	}
	if len(items[3].ToolViews) != 1 || viewKey(items[3].ToolViews[0]) != "v-1" {
		t.Fatalf("expected tool_views attached to tool_result, got %+v", items[3].ToolViews)
	}

	// Invalid / empty / null-items fallback equivalence.
	fallbacks := []struct {
		name string
		raw  json.RawMessage
		fold bool
	}{
		{name: "empty", raw: nil, fold: true},
		{name: "invalid_json", raw: json.RawMessage(`{broken`), fold: true},
		{name: "non_object_json", raw: json.RawMessage(`[1,2,3]`), fold: true},
		{name: "invalid_items_field", raw: json.RawMessage(`{"items":"oops","keep":true}`), fold: true},
		{name: "null_items_fold_true", raw: json.RawMessage(`{"items":null,"keep":true}`), fold: true},
		{name: "null_items_fold_false", raw: json.RawMessage(`{"items":null,"keep":true}`), fold: false},
	}
	for _, tc := range fallbacks {
		t.Run("fallback_"+tc.name, func(t *testing.T) {
			legacyNode := newEquivalenceNode(sid, t0)
			singleNode := newEquivalenceNode(sid, t0)
			p := runtimeCallParams{SessionID: sid, FoldWork: tc.fold}
			want := legacyRuntimeItemsPipeline(legacyNode, sid, tc.raw, p)
			got := singleNode.processRuntimeItemsPayload(sid, tc.raw, p)
			if !bytes.Equal(want, got) {
				t.Fatalf("fallback mismatch for %s:\n got: %s\nwant: %s", tc.name, string(got), string(want))
			}
		})
	}
}

func newPipeRuntimeConn(t *testing.T, handler func(ctx context.Context, method string, params json.RawMessage) (any, error)) *runtimeConn {
	t.Helper()
	c2sR, c2sW := io.Pipe()
	s2cR, s2cW := io.Pipe()

	clientPeer := rpc.New("node-test", c2sW)
	serverPeer := rpc.New("rt-test", s2cW)
	serverPeer.OnRequest = handler

	ctx, cancel := context.WithCancel(context.Background())
	clientDone := make(chan struct{})
	serverDone := make(chan struct{})
	go func() {
		defer close(clientDone)
		_ = clientPeer.Serve(ctx, s2cR)
	}()
	go func() {
		defer close(serverDone)
		_ = serverPeer.Serve(ctx, c2sR)
	}()
	t.Cleanup(func() {
		cancel()
		_ = c2sW.Close()
		_ = s2cW.Close()
		_ = c2sR.Close()
		_ = s2cR.Close()
		<-clientDone
		<-serverDone
	})

	return &runtimeConn{
		peer:  clientPeer,
		hello: runtimeHello{Runtime: "fake-rt", Name: "FakeRT"},
	}
}

func TestRuntimeSessionItemsSingleflightCoalescesAndIsolatesCancel(t *testing.T) {
	t.Run("coalesce_and_single_caller_cancel_does_not_abort_peers", func(t *testing.T) {
		var calls atomic.Int32
		started := make(chan struct{}, 4)
		release := make(chan struct{})
		rtCtxCanceled := make(chan struct{}, 1)

		h := newPipeRuntimeConn(t, func(ctx context.Context, method string, params json.RawMessage) (any, error) {
			if method != "session.items" {
				return nil, errors.New("unexpected method: " + method)
			}
			calls.Add(1)
			started <- struct{}{}
			select {
			case <-release:
				return json.RawMessage(`{"session_id":"rt-1","extra":"ok","items":[{"id":"i1","seq":1,"role":"assistant","kind":"text","text":"hello"}]}`), nil
			case <-ctx.Done():
				rtCtxCanceled <- struct{}{}
				return nil, ctx.Err()
			}
		})

		n := &Node{}
		p1 := json.RawMessage(`{"session_id":"rt-1","fold_work":false,"before_seq":0}`)
		p2 := json.RawMessage(`{ "before_seq": 0, "fold_work": false, "session_id": "rt-1" }`)
		p3 := json.RawMessage(`{"fold_work":false,"session_id":"rt-1","before_seq":0}`)

		type result struct {
			raw json.RawMessage
			err error
		}
		ctxA, cancelA := context.WithCancel(context.Background())
		defer cancelA()
		resA := make(chan result, 1)
		resB := make(chan result, 1)
		resC := make(chan result, 1)

		callOne := func(ctx context.Context, params json.RawMessage, ch chan<- result) {
			res, err, handled := n.runtimeHandle(ctx, h, "session.items", params)
			if !handled {
				ch <- result{err: errors.New("not handled")}
				return
			}
			raw, _ := res.(json.RawMessage)
			ch <- result{raw: raw, err: err}
		}

		go callOne(ctxA, p1, resA)
		<-started

		// Joiners enter while the first request is in flight.
		go callOne(context.Background(), p2, resB)
		go callOne(context.Background(), p3, resC)

		// Wait until both joiners are registered on the in-flight entry (no time.Sleep).
		key, ok := normalizeSessionItemsKey(h, "rt-1", p1)
		if !ok {
			t.Fatal("expected valid singleflight key")
		}
		for {
			n.runtimeItemsFlights.mu.Lock()
			f := n.runtimeItemsFlights.flights[key]
			waiters := 0
			if f != nil {
				waiters = f.waiters
			}
			n.runtimeItemsFlights.mu.Unlock()
			if waiters == 3 {
				break
			}
		}

		// Cancel caller A: only A should fail; the underlying RPC must stay alive for B and C.
		cancelA()
		gotA := <-resA
		if !errors.Is(gotA.err, context.Canceled) {
			t.Fatalf("caller A err = %v, want context.Canceled", gotA.err)
		}
		select {
		case <-rtCtxCanceled:
			t.Fatal("underlying runtime RPC was canceled while peers were still waiting")
		default:
		}

		close(release)
		gotB := <-resB
		gotC := <-resC
		if gotB.err != nil || gotC.err != nil {
			t.Fatalf("peer errors: B=%v C=%v", gotB.err, gotC.err)
		}
		if calls.Load() != 1 {
			t.Fatalf("runtime RPC count = %d, want 1", calls.Load())
		}
		if !bytes.Equal(gotB.raw, gotC.raw) {
			t.Fatalf("peer payloads differ: B=%s C=%s", string(gotB.raw), string(gotC.raw))
		}

		// Mutating B's returned byte slice must not mutate C's copy.
		origC := string(gotC.raw)
		if len(gotB.raw) > 0 {
			gotB.raw[0] = 'X'
		}
		if string(gotC.raw) != origC {
			t.Fatal("mutating one caller's response mutated a peer's response slice")
		}

		// After the flight completes, a subsequent identical call must not hit a stale cache.
		resAfter, errAfter, handled := n.runtimeHandle(context.Background(), h, "session.items", p1)
		if !handled || errAfter != nil || len(resAfter.(json.RawMessage)) == 0 {
			t.Fatalf("post-flight call failed: handled=%v err=%v", handled, errAfter)
		}
		if calls.Load() != 2 {
			t.Fatalf("post-flight runtime RPC count = %d, want 2 (no stale caching)", calls.Load())
		}
	})

	t.Run("all_waiters_canceled_cancels_underlying_flight_and_invalidate_breaks_join", func(t *testing.T) {
		var calls atomic.Int32
		started := make(chan struct{}, 2)
		flightCanceled := make(chan struct{}, 1)

		n := &Node{}
		h := &runtimeConn{hello: runtimeHello{Runtime: "fake-rt"}}
		key, ok := normalizeSessionItemsKey(h, "rt-2", json.RawMessage(`{"session_id":"rt-2","before_seq":0}`))
		if !ok {
			t.Fatal("expected valid key")
		}

		run := func(ctx context.Context) (json.RawMessage, error) {
			calls.Add(1)
			started <- struct{}{}
			<-ctx.Done()
			flightCanceled <- struct{}{}
			return nil, ctx.Err()
		}

		ctx1, cancel1 := context.WithCancel(context.Background())
		ctx2, cancel2 := context.WithCancel(context.Background())
		err1 := make(chan error, 1)
		err2 := make(chan error, 1)

		go func() {
			_, err := n.runtimeItemsFlights.do(ctx1, key, run)
			err1 <- err
		}()
		<-started

		go func() {
			_, err := n.runtimeItemsFlights.do(ctx2, key, run)
			err2 <- err
		}()
		for {
			n.runtimeItemsFlights.mu.Lock()
			f := n.runtimeItemsFlights.flights[key]
			waiters := 0
			if f != nil {
				waiters = f.waiters
			}
			n.runtimeItemsFlights.mu.Unlock()
			if waiters == 2 {
				break
			}
		}

		// Canceling first waiter keeps flight running.
		cancel1()
		if err := <-err1; !errors.Is(err, context.Canceled) {
			t.Fatalf("waiter 1 err = %v, want context.Canceled", err)
		}
		select {
		case <-flightCanceled:
			t.Fatal("flight canceled while waiter 2 was still active")
		default:
		}

		// Canceling the last waiter cancels the underlying flight context immediately.
		cancel2()
		if err := <-err2; !errors.Is(err, context.Canceled) {
			t.Fatalf("waiter 2 err = %v, want context.Canceled", err)
		}
		<-flightCanceled
		if calls.Load() != 1 {
			t.Fatalf("calls = %d, want 1", calls.Load())
		}

		// Invalidate detaches an in-flight read so post-write reads start a fresh RPC while pre-write readers finish.
		started1 := make(chan struct{}, 1)
		release1 := make(chan struct{})
		started2 := make(chan struct{}, 1)
		release2 := make(chan struct{})
		var seq atomic.Int32

		runWriteBarrier := func(ctx context.Context) (json.RawMessage, error) {
			n := seq.Add(1)
			if n == 1 {
				started1 <- struct{}{}
				<-release1
				return json.RawMessage(`{"items":[],"gen":1}`), nil
			}
			started2 <- struct{}{}
			<-release2
			return json.RawMessage(`{"items":[],"gen":2}`), nil
		}

		out1 := make(chan json.RawMessage, 1)
		out2 := make(chan json.RawMessage, 1)
		go func() {
			raw, err := n.runtimeItemsFlights.do(context.Background(), key, runWriteBarrier)
			if err != nil {
				t.Errorf("read 1 err: %v", err)
			}
			out1 <- raw
		}()
		<-started1

		n.runtimeItemsFlights.invalidate("rt-2")

		go func() {
			raw, err := n.runtimeItemsFlights.do(context.Background(), key, runWriteBarrier)
			if err != nil {
				t.Errorf("read 2 err: %v", err)
			}
			out2 <- raw
		}()
		<-started2

		close(release1)
		close(release2)
		if got := string(<-out1); got != `{"items":[],"gen":1}` {
			t.Fatalf("pre-write read got %s", got)
		}
		if got := string(<-out2); got != `{"items":[],"gen":2}` {
			t.Fatalf("post-write read got %s", got)
		}
	})
}
