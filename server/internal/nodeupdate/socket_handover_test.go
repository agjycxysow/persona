package nodeupdate

import (
	"encoding/json"
	"strings"
	"testing"
)

// socket_handover is optional both ways: an older image's check reads as false (it is handed no sockets), and an
// image that cannot hand sockets over leaves the field out.
func TestCheckSocketHandoverIsOptional(t *testing.T) {
	var old Check
	if err := json.Unmarshal([]byte(`{"version":"v1","os":"linux","arch":"amd64","resident_handover":true}`), &old); err != nil {
		t.Fatal(err)
	}
	if !old.ResidentHandover || old.SocketHandover {
		t.Fatalf("older check %+v", old)
	}
	b, _ := json.Marshal(Check{Version: "v2", ResidentHandover: true, SocketHandover: true})
	if !strings.Contains(string(b), `"socket_handover":true`) {
		t.Fatalf("wire %s", b)
	}
	if b, _ := json.Marshal(Check{Version: "v2"}); strings.Contains(string(b), "socket_handover") {
		t.Fatalf("absent field written: %s", b)
	}
}
