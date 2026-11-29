package devices

import (
	"encoding/json"
	"testing"
	"time"

	"github.com/nwverse/persona/server/internal/nodeproto"
	"github.com/nwverse/persona/server/internal/proto"
)

// The machine shows the node process its manager talks to while it is online, nothing while offline or for a node
// that reports none (an older node), and never a partial one.
func TestMachineSnapshotCarriesTheNodeInstance(t *testing.T) {
	d := newTestDevices(t)
	m := newMachine(d, MachineConfig{ID: "box", Name: "box"})
	inst := &proto.NodeInstance{ID: "6f1c2a3b-0d4e-4f5a-8b6c-7d8e9f0a1b2c", PID: 4242, StartedAt: time.Unix(1764331200, 0).UTC()}
	m.info = proto.NodeInfo{Protocol: nodeproto.Version, Capabilities: []string{nodeproto.Sessions, nodeproto.NodeInstance}, Instance: inst}

	if got := m.snapshot().NodeInstance; got != nil {
		t.Fatalf("offline machine shows instance %+v", got)
	}
	m.online = true
	got := m.snapshot().NodeInstance
	if got == nil || *got != *inst {
		t.Fatalf("online instance %+v", got)
	}
	got.ID = "changed"
	if m.info.Instance.ID != inst.ID || m.snapshot().NodeInstance.ID != inst.ID {
		t.Fatal("the snapshot shares the stored node.info")
	}

	m.info.Instance = &proto.NodeInstance{ID: "x"} // partial: read as none
	if got := m.snapshot().NodeInstance; got != nil {
		t.Errorf("partial instance shown %+v", got)
	}
	m.info = proto.NodeInfo{Protocol: nodeproto.Version, Capabilities: []string{nodeproto.Sessions}} // an older node
	if got := m.snapshot().NodeInstance; got != nil {
		t.Errorf("older node shows instance %+v", got)
	}
}

// node_instance_v1 is optional both ways: a newer manager still drives a node without it (and a node from before
// the handshake is never taken to have it or the reserved hot-update names), and an older node.info decodes as before.
func TestNodeInstanceIsOptionalForCompatibility(t *testing.T) {
	without := proto.NodeInfo{Protocol: nodeproto.Version, ProtocolMin: nodeproto.MinManagerVersion, Capabilities: []string{nodeproto.Sessions}}
	if c := compatOf(without); c.Incompatible != "" {
		t.Fatalf("node without %s is %q", nodeproto.NodeInstance, c.Incompatible)
	}
	if nodeHas(without, nodeproto.NodeInstance) {
		t.Error("a node that did not announce it has it")
	}
	legacy := proto.NodeInfo{Version: "v0.1"}
	for _, c := range []string{nodeproto.NodeInstance, nodeproto.NodeRunner, nodeproto.NodeHotUpdate} {
		if nodeHas(legacy, c) {
			t.Errorf("a node from before the handshake is taken to have %s", c)
		}
	}
	with := without
	with.Capabilities = append(with.Capabilities, nodeproto.NodeInstance)
	if !nodeHas(with, nodeproto.NodeInstance) || compatOf(with).Incompatible != "" {
		t.Error("node announcing node_instance_v1")
	}

	var newer proto.NodeInfo // a newer node's node.info with fields this manager may not know yet
	if err := json.Unmarshal([]byte(`{"protocol":1,"capabilities":["sessions","node_instance_v1","node_hot_update_v1"],"instance":{"id":"a","pid":5,"started_at":"2026-11-28T00:00:00Z","generation":3},"future_field":true,"hostname":"box","os":"linux","arch":"arm64","home":"/h","herdr_version":"","claude_version":"","version":"v9"}`), &newer); err != nil {
		t.Fatal(err)
	}
	if !newer.Instance.Valid() || newer.Instance.PID != 5 || compatOf(newer).Incompatible != "" {
		t.Errorf("newer node %+v incompatible %q", newer.Instance, compatOf(newer).Incompatible)
	}
}
