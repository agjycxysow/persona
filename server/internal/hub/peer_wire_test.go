package hub

import (
	"encoding/json"
	"testing"

	"github.com/nwverse/persona/server/internal/buswire"
	"github.com/nwverse/persona/server/internal/wireids"
)

// The peer-link calls keep the wire they had before they were typed (#18101).
func TestPeerHelloMethodKeepsLegacyWire(t *testing.T) {
	t.Run("with version", func(t *testing.T) {
		checkPeerWire(t, peerHelloMethod, "hello",
			peerHello{HubID: wireids.HubID("hub-test"), Name: "Test Hub", Version: "1.2.3", Epoch: 42},
			`{"hub_id":"hub-test","name":"Test Hub","version":"1.2.3","epoch":42}`)
	})
	t.Run("without version", func(t *testing.T) {
		checkPeerWire(t, peerHelloMethod, "hello",
			peerHello{HubID: wireids.HubID("hub-test"), Name: "Test Hub"},
			`{"hub_id":"hub-test","name":"Test Hub","epoch":0}`)
	})
}

func TestPeerUnpairMethodKeepsLegacyWire(t *testing.T) {
	checkPeerWire(t, peerUnpairMethod, "unpair", buswire.None{}, `{}`)
}

// Both directions use the same wire type for each of these methods.
func checkPeerWire[T comparable](t *testing.T, method buswire.Method[T, T], wantName string, value T, wantJSON string) {
	t.Helper()
	if method.Name != wantName {
		t.Fatalf("method = %q, want %q", method.Name, wantName)
	}
	raw, err := json.Marshal(value)
	if err != nil || string(raw) != wantJSON {
		t.Fatalf("wire value = %s, %v, want %s", raw, err, wantJSON)
	}
	var decoded T
	if err := json.Unmarshal(raw, &decoded); err != nil || decoded != value {
		t.Fatalf("decoded value = %#v, %v, want %#v", decoded, err, value)
	}
}
