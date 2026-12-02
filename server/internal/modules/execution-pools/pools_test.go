package executionpools

import (
	"context"
	"encoding/json"
	"net/http"
	"slices"
	"sync"
	"testing"
	"time"

	"github.com/nwverse/persona/server/internal/assistantwire"
	"github.com/nwverse/persona/server/internal/i18n"
	"github.com/nwverse/persona/server/internal/proto"
)

func TestModuleManifest(t *testing.T) {
	var m Module
	info := m.Info()
	if info.ID != "execution-pools" || info.Feature != "module.execution-pools" {
		t.Fatalf("manifest = %+v", info)
	}
	if err := m.Register(nil); err != nil {
		t.Fatalf("Register = %v", err)
	}
}

func TestPoolsCRUDRollbackAndLegacyRef(t *testing.T) {
	h := newFakeHost(t)
	ctx := context.Background()
	if err := h.settings.PutSetting(ctx, execPoolsKey, []storedExecutionPool{{proto.ExecutionPoolConfig{
		ID: "dev", Launcher: "codex", LegacyRef: "tier:dev", Source: proto.PoolSourceExplicit,
	}}}); err != nil {
		t.Fatal(err)
	}
	svc := New(h)

	// Reserved IDs are rejected.
	for _, bad := range []string{"slots", "rollback", "resolve"} {
		if code, body := callRoute(t, svc, "PUT", "/api/v1/execution/pools/"+bad, `{"spec":{"runtime":"codex","channel":"gw","model":"m1"}}`, "full"); code != 400 {
			t.Errorf("PUT reserved %q = %d %s, want 400", bad, code, body)
		}
	}

	// Read role is forbidden from mutating.
	if code, body := callRoute(t, svc, "PUT", "/api/v1/execution/pools/coding", `{"spec":{"runtime":"codex","channel":"gw","model":"m1"}}`, "read"); code != http.StatusForbidden {
		t.Fatalf("read role PUT = %d %s, want 403", code, body)
	}

	// LegacyRef is server-owned: existing kept, client-supplied dropped on new pool.
	savedCustom, err := svc.saveExecutionPool(ctx, proto.ExecutionPoolConfig{ID: "custom", Launcher: "codex", LegacyRef: "tier:x", Source: "other"}, nil)
	if err != nil || savedCustom.LegacyRef != "" || savedCustom.Source != proto.PoolSourceExplicit {
		t.Fatalf("savedCustom = %+v, err=%v", savedCustom, err)
	}
	savedDev, err := svc.saveExecutionPool(ctx, proto.ExecutionPoolConfig{ID: "dev", Launcher: "codex", LegacyRef: "tier:other"}, nil)
	if err != nil || savedDev.LegacyRef != "tier:dev" {
		t.Fatalf("savedDev = %+v, err=%v", savedDev, err)
	}

	// Optimistic revision conflict, delete, rollback, undo rollback.
	rev := int64(99)
	if _, err := svc.saveExecutionPool(ctx, proto.ExecutionPoolConfig{ID: "custom", Launcher: "codex"}, &rev); err != errPoolRevision {
		t.Fatalf("stale save err = %v, want errPoolRevision", err)
	}
	if err := svc.deleteExecutionPool(ctx, "custom", nil); err != nil {
		t.Fatal(err)
	}
	if _, ok := svc.lookupEffectivePool(ctx, "custom"); ok {
		t.Fatal("deleted pool still found")
	}
	if err := svc.rollbackExecutionPools(ctx, nil); err != nil {
		t.Fatal(err)
	}
	if _, ok := svc.lookupEffectivePool(ctx, "custom"); !ok {
		t.Fatal("rollback did not restore custom pool")
	}
	if err := svc.rollbackExecutionPools(ctx, nil); err != nil {
		t.Fatal(err)
	}
	if _, ok := svc.lookupEffectivePool(ctx, "custom"); ok {
		t.Fatal("second rollback did not undo restore")
	}
}

func TestTopologyAndProjectPlacement(t *testing.T) {
	h := newFakeHost(t)
	svc := New(h)

	if code, body := callRoute(t, svc, "PUT", "/api/v1/execution/topology", `{
		"revision": 0,
		"zones": [{"id":"empty","name":"Empty","machines":[]}, {"id":"office","name":"Office","machines":["m2"]}],
		"project_routes": [{"id":"secret","name":"Secret","zone":"empty"}, {"id":"site","name":"Site","zone":"office"}]
	}`, "full"); code != 200 {
		t.Fatalf("PUT topology = %d %s", code, body)
	}
	if code, body := callRoute(t, svc, "PUT", "/api/v1/execution/topology", `{"revision":0}`, "full"); code != 409 {
		t.Fatalf("stale topology PUT = %d %s, want 409", code, body)
	}
	if code, body := callRoute(t, svc, "PUT", "/api/v1/execution/pools/coding", `{"spec":{"runtime":"codex","channel":"gw","model":"m1"}}`, "full"); code != 200 {
		t.Fatalf("PUT pool = %d %s", code, body)
	}

	resEmpty, err := svc.resolveExecutionPool(context.Background(), proto.ExecutionPoolResolveRequest{Pool: "coding", Project: "secret"}, i18n.En)
	if err != nil || resEmpty.Machine != "" || resEmpty.Reason != poolReasonNoReadyMachine {
		t.Fatalf("empty zone resolve = %+v, err=%v", resEmpty, err)
	}
	resOffice, err := svc.resolveExecutionPool(context.Background(), proto.ExecutionPoolResolveRequest{Pool: "coding", Project: "site"}, i18n.En)
	if err != nil || resOffice.Machine != "m2" {
		t.Fatalf("office zone resolve = %+v, err=%v", resOffice, err)
	}
}

func TestReserveConcurrentAtomicCapAndTTLExpiry(t *testing.T) {
	h := newFakeHost(t)
	svc := New(h)
	ctx := context.Background()

	if _, err := svc.saveExecutionPool(ctx, proto.ExecutionPoolConfig{
		ID:                 "capped",
		Kind:               proto.ExecutionPoolNode,
		MemberMode:         proto.PoolMembersExplicit,
		Machines:           []string{"m1"},
		Spec:               proto.ExecutionSpec{Runtime: "claude", Channel: "native:claude"},
		MaxConcurrentTasks: 2,
	}, nil); err != nil {
		t.Fatal(err)
	}

	const workers = 12
	start := make(chan struct{})
	var wg sync.WaitGroup
	var mu sync.Mutex
	var granted []assistantwire.ExecutionPoolReservationID
	var saturated int
	for range workers {
		wg.Add(1)
		go func() {
			defer wg.Done()
			<-start
			res, id, err := svc.reserveExecutionPool(ctx, proto.ExecutionPoolResolveRequest{Pool: "capped"}, i18n.En)
			if err != nil {
				t.Errorf("reserve: %v", err)
				return
			}
			mu.Lock()
			defer mu.Unlock()
			if res.Saturated {
				if id != "" {
					t.Errorf("saturated result minted id %q", id)
				}
				saturated++
				return
			}
			granted = append(granted, id)
		}()
	}
	close(start)
	wg.Wait()
	if len(granted) != 2 || saturated != workers-2 {
		t.Fatalf("granted=%d saturated=%d", len(granted), saturated)
	}
	if !svc.releaseExecutionPoolSlot(granted[0]) || svc.releaseExecutionPoolSlot(granted[0]) {
		t.Fatal("release idempotency failed")
	}
	svc.releaseExecutionPoolSlot(granted[1])

	// TTL automatic reclamation and late-release safety.
	svc.reservationTTL = 40 * time.Millisecond
	if _, err := svc.saveExecutionPool(ctx, proto.ExecutionPoolConfig{
		ID:                 "one",
		Kind:               proto.ExecutionPoolNode,
		MemberMode:         proto.PoolMembersExplicit,
		Machines:           []string{"m1"},
		Spec:               proto.ExecutionSpec{Runtime: "claude", Channel: "native:claude"},
		MaxConcurrentTasks: 1,
	}, nil); err != nil {
		t.Fatal(err)
	}
	res1, id1, err := svc.reserveExecutionPool(ctx, proto.ExecutionPoolResolveRequest{Pool: "one"}, i18n.En)
	if err != nil || res1.Saturated || id1 == "" {
		t.Fatalf("initial reserve = %+v id=%q err=%v", res1, id1, err)
	}
	resBusy, idBusy, err := svc.reserveExecutionPool(ctx, proto.ExecutionPoolResolveRequest{Pool: "one"}, i18n.En)
	if err != nil || !resBusy.Saturated || idBusy != "" {
		t.Fatalf("expected saturated before TTL: %+v id=%q err=%v", resBusy, idBusy, err)
	}
	timeout := time.After(2 * time.Second)
	for h.GroupClaims("pool:one") > 0 {
		select {
		case <-h.claimFreed:
		case <-timeout:
			t.Fatal("timed out waiting for reservation TTL expiry")
		}
	}
	if got := h.GroupClaims("pool:one"); got != 0 {
		t.Fatalf("groupClaims did not expire to 0, got %d", got)
	}
	res2, id2, err := svc.reserveExecutionPool(ctx, proto.ExecutionPoolResolveRequest{Pool: "one"}, i18n.En)
	if err != nil || res2.Saturated || id2 == "" {
		t.Fatalf("reclaimed reserve = %+v id=%q err=%v", res2, id2, err)
	}
	if svc.releaseExecutionPoolSlot(id1) {
		t.Fatalf("late release of expired id %q returned true", id1)
	}
	if got := h.GroupClaims("pool:one"); got != 1 {
		t.Fatalf("groupClaims after late expired release = %d, want 1", got)
	}
	svc.releaseExecutionPoolSlot(id2)
	if got := h.GroupClaims("pool:one"); got != 0 {
		t.Fatalf("groupClaims after release = %d, want 0", got)
	}
}

func TestAdmissionLimitAndHandleBus(t *testing.T) {
	h := newFakeHost(t)
	svc := New(h)
	ctx := context.Background()

	if _, err := svc.saveExecutionPool(ctx, proto.ExecutionPoolConfig{
		ID:                 "coding",
		Kind:               proto.ExecutionPoolNode,
		MemberMode:         proto.PoolMembersExplicit,
		Machines:           []string{"m1", "m2"},
		Spec:               proto.ExecutionSpec{Runtime: "codex", Channel: "gw", Model: "m1"},
		MaxConcurrentTasks: 3,
	}, nil); err != nil {
		t.Fatal(err)
	}
	name, launchers, capVal, ok := svc.AdmissionLimit(ctx, "coding", "gw-codex")
	if !ok || name != "pool:coding" || capVal != 3 || !slices.Contains(launchers, "gw-codex") {
		t.Fatalf("AdmissionLimit = (%q, %v, %d, %v)", name, launchers, capVal, ok)
	}

	raw, _ := json.Marshal(assistantwire.ExecutionPoolResolveParams{
		Request: proto.ExecutionPoolResolveRequest{Pool: "coding", StickyMachine: "box-2"},
		Lang:    "en",
	})
	out, err := svc.HandleBus(ctx, assistantwire.MethodExecutionPoolReserve, func(v any) error { return json.Unmarshal(raw, v) })
	if err != nil {
		t.Fatalf("HandleBus reserve: %v", err)
	}
	rr := out.(assistantwire.ExecutionPoolReserveResult)
	if rr.Result.Machine != "m2" || !rr.Result.StickyHit || rr.ReservationID == "" {
		t.Fatalf("HandleBus reserve = %+v", rr)
	}
	relRaw, _ := json.Marshal(assistantwire.ExecutionPoolReleaseParams{ReservationID: rr.ReservationID})
	relOut, err := svc.HandleBus(ctx, assistantwire.MethodExecutionPoolRelease, func(v any) error { return json.Unmarshal(relRaw, v) })
	if err != nil || !relOut.(assistantwire.ExecutionPoolReleaseResult).Released {
		t.Fatalf("HandleBus release = %+v, err=%v", relOut, err)
	}
}
