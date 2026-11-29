package proto

import (
	"encoding/json"
	"testing"
	"time"
	"unsafe"
)

func TestSessionRoutesCopyOnWriteAndRoundTrip(t *testing.T) {
	at := time.Date(2026, 11, 28, 15, 4, 5, 0, time.UTC)
	routes := []SessionRoute{
		{Kind: SessionRouteAppServer, ID: "as-1", Live: true, Loaded: true, Joined: true, LastActive: at},
		{Kind: SessionRouteRuntime, ID: "paseo/paseo-1", Live: true, LastActive: at},
	}

	var base Session
	base.SessionID = "paseo-1"
	if base.Routes() != nil || base.Hierarchy != nil {
		t.Fatalf("empty session unexpectedly allocated routes/hierarchy")
	}

	// Setting routes does not mutate a prior copy.
	copyBefore := base
	base.SetRoutes(routes)
	if copyBefore.Routes() != nil {
		t.Fatalf("prior copy mutated: %+v", copyBefore.Routes())
	}
	if !SameSessionRoutes(base.Routes(), routes) {
		t.Fatalf("Routes = %+v, want %+v", base.Routes(), routes)
	}

	// Mutating the caller's slice does not affect stored routes.
	routes[0].ID = "mutated"
	if base.Routes()[0].ID != "as-1" {
		t.Fatalf("stored routes aliased caller slice: %+v", base.Routes())
	}

	// Clearing routes releases the sparse hierarchy when nothing else is set.
	cleared := base
	cleared.SetRoutes(nil)
	if cleared.Routes() != nil || cleared.Hierarchy != nil {
		t.Fatalf("clearing routes left hierarchy: %+v", cleared.Hierarchy)
	}
	if len(base.Routes()) != 2 {
		t.Fatalf("clearing copy mutated original: %+v", base.Routes())
	}

	// Wire JSON carries top-level "routes" when present and omits it when absent.
	b, err := json.Marshal(base)
	if err != nil {
		t.Fatal(err)
	}
	var decoded Session
	if err := json.Unmarshal(b, &decoded); err != nil {
		t.Fatal(err)
	}
	if !SameSessionRoutes(decoded.Routes(), base.Routes()) {
		t.Fatalf("round-trip Routes = %+v, want %+v", decoded.Routes(), base.Routes())
	}
	bEmpty, err := json.Marshal(cleared)
	if err != nil {
		t.Fatal(err)
	}
	var raw map[string]json.RawMessage
	if err := json.Unmarshal(bEmpty, &raw); err != nil {
		t.Fatal(err)
	}
	if _, ok := raw["routes"]; ok {
		t.Fatalf("single-route session unexpectedly serialized routes: %s", raw["routes"])
	}

	if unsafe.Sizeof(uintptr(0)) == 8 && unsafe.Sizeof(Session{}) > sessionSizeClass-mallocHeader {
		t.Fatalf("Session size %d exceeded %d", unsafe.Sizeof(Session{}), sessionSizeClass-mallocHeader)
	}
}
