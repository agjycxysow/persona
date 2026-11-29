package hub

import (
	"encoding/json"
	"testing"

	"github.com/nwverse/persona/server/internal/proto"
)

// The hub's own typed events marshal to the bytes of the maps they replace (typed core plan P7, #15397).
func TestHubLocalEventsMatchTheirMapBytes(t *testing.T) {
	st := FleetState{Phase: "working"}
	view := updateView{}
	cases := []struct {
		name  string
		typed proto.HubEvent
		old   map[string]any
	}{
		{"fleet", newFleetEvent(st), map[string]any{"type": "fleet", "fleet": st}},
		{"hub_update", newHubUpdateEvent(view), map[string]any{"type": "hub_update", "update": view}},
	}
	for _, tc := range cases {
		got, _ := json.Marshal(tc.typed)
		want, _ := json.Marshal(tc.old)
		if string(got) != string(want) {
			t.Errorf("%s:\n typed %s\n map   %s", tc.name, got, want)
		}
	}
}
