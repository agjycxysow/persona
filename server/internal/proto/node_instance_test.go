package proto

import (
	"encoding/json"
	"strings"
	"testing"
	"time"
)

// node.info's instance travels as {id, pid, started_at} and is left out when a node has none: new and old nodes and
// hubs read each other's node.info unchanged.
func TestNodeInfoInstanceWire(t *testing.T) {
	started := time.Date(2026, 11, 28, 12, 0, 0, 123, time.UTC)
	in := NodeInfo{Hostname: "box", Version: "v2", Instance: &NodeInstance{ID: "6f1c2a3b-0d4e-4f5a-8b6c-7d8e9f0a1b2c", PID: 4242, StartedAt: started}}
	b, err := json.Marshal(in)
	if err != nil {
		t.Fatal(err)
	}
	if !strings.Contains(string(b), `"instance":{"id":"6f1c2a3b-0d4e-4f5a-8b6c-7d8e9f0a1b2c","pid":4242,"started_at":"2026-11-28T12:00:00.000000123Z"}`) {
		t.Fatalf("wire %s", b)
	}
	var out NodeInfo
	if err := json.Unmarshal(b, &out); err != nil {
		t.Fatal(err)
	}
	if !out.Instance.Valid() || *out.Instance != *in.Instance {
		t.Fatalf("round trip %+v", out.Instance)
	}

	// An older node: no instance at all, and nothing about it in what a newer hub sends on.
	var old NodeInfo
	if err := json.Unmarshal([]byte(`{"hostname":"box","os":"linux","arch":"amd64","home":"/home/me","herdr_version":"","claude_version":"","version":"v1"}`), &old); err != nil {
		t.Fatal(err)
	}
	if old.Instance != nil || old.Instance.Valid() {
		t.Fatalf("old node instance %+v", old.Instance)
	}
	if b, _ := json.Marshal(old); strings.Contains(string(b), "instance") {
		t.Fatalf("absent instance was written: %s", b)
	}

	// An older hub reads a newer node's node.info into its own type, without the field: everything else intact.
	type oldHubNodeInfo struct {
		Hostname string `json:"hostname"`
		Version  string `json:"version"`
	}
	var oh oldHubNodeInfo
	if err := json.Unmarshal(b, &oh); err != nil {
		t.Fatal(err)
	}
	var full oldHubNodeInfo
	nb, _ := json.Marshal(in)
	if err := json.Unmarshal(nb, &full); err != nil || full.Hostname != "box" || full.Version != "v2" {
		t.Fatalf("older hub reading a newer node: %+v %v", full, err)
	}
}

// Only a whole instance counts: a node that sends part of one is read as not reporting it.
func TestNodeInstanceValid(t *testing.T) {
	now := time.Now()
	for name, c := range map[string]struct {
		i    *NodeInstance
		want bool
	}{
		"nil":      {nil, false},
		"empty":    {&NodeInstance{}, false},
		"no id":    {&NodeInstance{PID: 1, StartedAt: now}, false},
		"no pid":   {&NodeInstance{ID: "x", StartedAt: now}, false},
		"bad pid":  {&NodeInstance{ID: "x", PID: -3, StartedAt: now}, false},
		"no start": {&NodeInstance{ID: "x", PID: 1}, false},
		"whole":    {&NodeInstance{ID: "x", PID: 1, StartedAt: now}, true},
	} {
		if got := c.i.Valid(); got != c.want {
			t.Errorf("%s: Valid() = %v, want %v", name, got, c.want)
		}
	}
}

// The machine snapshot's node_instance is optional: absent when the manager knows none.
func TestMachineNodeInstanceWire(t *testing.T) {
	b, _ := json.Marshal(Machine{ID: "box"})
	if strings.Contains(string(b), "node_instance") {
		t.Fatalf("absent node_instance was written: %s", b)
	}
	m := Machine{ID: "box", NodeInstance: &NodeInstance{ID: "a", PID: 7, StartedAt: time.Unix(0, 0).UTC()}}
	b, _ = json.Marshal(m)
	if !strings.Contains(string(b), `"node_instance":{"id":"a","pid":7,"started_at":"1970-01-01T00:00:00Z"}`) {
		t.Fatalf("wire %s", b)
	}
}
