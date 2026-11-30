package extmgr

import (
	"errors"
	"net/http"
	"path"
	"strings"
)

// The manager's half of the hub's outward write gate (hub/messaging_write_gate.go): a write under
// /api/v1/messaging/<source>/ or the old /api/v1/lark/ is passed to its extension only for one of the user's own
// signed-in devices (byOwnDevice), as the hub's headers say. The hub refuses the rest before relaying; this holds
// when a request reaches the manager some other way, or a hub without the gate relays it. Agents send through their
// connector gate, which the user confirms on the phone, and never through these routes.

// codeMessagingWriteNeedsDevice is the 403 such a write gets (the hub's code).
const codeMessagingWriteNeedsDevice = "messaging_write_needs_device"

var errMessagingWriteNeedsDevice = errors.New("sending through a messaging source needs one of your own signed-in devices; agents send through their connector, which you confirm on the phone")

// messagingOutwardWrite says whether a request is a write under a messaging source or the old Lark API: any method
// but GET, HEAD and OPTIONS.
func messagingOutwardWrite(method, p string) bool {
	switch method {
	case http.MethodGet, http.MethodHead, http.MethodOptions:
		return false
	}
	if p = path.Clean("/" + p); p == "/api/v1/messaging" {
		return false
	}
	return strings.HasPrefix(p, "/api/v1/messaging/") || p == "/api/v1/lark" || strings.HasPrefix(p, "/api/v1/lark/")
}

// refuseMessagingWrite answers 403 when r is an outward messaging write that is not from one of the user's own
// devices, and says whether it did.
func refuseMessagingWrite(w http.ResponseWriter, r *http.Request) bool {
	if !messagingOutwardWrite(r.Method, r.URL.Path) || byOwnDevice(r.Context()) && principalOf(r.Context()).Extension == "" {
		return false
	}
	writeErrCode(w, http.StatusForbidden, codeMessagingWriteNeedsDevice, errMessagingWriteNeedsDevice)
	return true
}
