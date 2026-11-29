package node

import (
	"context"
	"encoding/json"
	"os"
	"slices"
	"testing"
	"time"

	"github.com/nwverse/persona/server/internal/nodeproto"
)

// node.info says which process answers: this one's PID, when it started, and an id that stays the same for the
// process's life; the capability says so, and the reserved hot-update names are not claimed.
func TestNodeInfoReportsItsProcessInstance(t *testing.T) {
	n, _ := testNode(t)
	info := n.info(context.Background())
	if !info.Instance.Valid() {
		t.Fatalf("instance %+v", info.Instance)
	}
	if info.Instance.PID != os.Getpid() {
		t.Errorf("pid %d, want %d", info.Instance.PID, os.Getpid())
	}
	if !uidPattern.MatchString(string(info.Instance.ID)) {
		t.Errorf("id %q is not a UUIDv4", info.Instance.ID)
	}
	if s := info.Instance.StartedAt; s.After(time.Now()) || s.Location() != time.UTC {
		t.Errorf("started_at %v", s)
	}
	again := n.info(context.Background())
	if *again.Instance != *info.Instance {
		t.Errorf("instance changed within one process: %+v then %+v", info.Instance, again.Instance)
	}
	again.Instance.ID = "changed" // a caller's copy: what the next node.info says is unchanged
	if n.info(context.Background()).Instance.ID != info.Instance.ID {
		t.Error("a caller changed the process's instance")
	}
	if !slices.Contains(info.Capabilities, nodeproto.NodeInstance) {
		t.Errorf("capabilities lack %q", nodeproto.NodeInstance)
	}
	for _, c := range nodeproto.Reserved {
		if slices.Contains(info.Capabilities, c) {
			t.Errorf("node announces reserved %q", c)
		}
	}
	b, _ := json.Marshal(info)
	var wire struct {
		Instance map[string]any `json:"instance"`
	}
	if err := json.Unmarshal(b, &wire); err != nil || len(wire.Instance) != 3 || wire.Instance["id"] == nil || wire.Instance["pid"] == nil || wire.Instance["started_at"] == nil {
		t.Errorf("wire instance %s (%v)", b, err)
	}
}

// Each process start makes its own id (an in-place exec keeps the PID but runs newProcessInstance again).
func TestEachProcessStartGetsItsOwnInstance(t *testing.T) {
	started := time.Date(2026, 11, 28, 1, 2, 3, 0, time.FixedZone("x", 3600))
	a := newProcessInstance(newUUID(), 99, started)
	b := newProcessInstance(newUUID(), 99, started)
	if a.ID == b.ID {
		t.Fatalf("two starts share id %q", a.ID)
	}
	if a.PID != 99 || !a.StartedAt.Equal(started) || a.StartedAt.Location() != time.UTC {
		t.Errorf("instance %+v", a)
	}
}
