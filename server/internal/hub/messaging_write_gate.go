package hub

import (
	"errors"
	"net/http"
	"path"
	"strings"
)

// The outward write gate of the messaging routes: what goes out to other people through a messaging source (a message,
// a reply, an attachment, a reaction, a pin, a document comment, a message action) is the user's own hand. The apps
// send them with their own device credential, and an agent's write goes through its connector gate, which asks the
// user on the phone (connector.Confirm, node/larkgate.go) before it runs. Neither comes here with anything else, so a
// write under /api/v1/messaging/<source>/ or the old /api/v1/lark/ is refused to every credential that is not a
// signed-in device of the user's: the hub's own token (on loopback too: any process that read hub.json has it), an
// extension's token whatever its scopes, a pairing code not yet traded, and any other role.

// codeMessagingWriteNeedsDevice is the 403 such a write gets.
const codeMessagingWriteNeedsDevice = "messaging_write_needs_device"

// errMessagingWriteNeedsDevice is what the 403 says.
var errMessagingWriteNeedsDevice = errors.New("sending through a messaging source needs one of your own signed-in devices; agents send through their connector, which you confirm on the phone")

// messagingOutwardWrite says whether a request is a write under a messaging source or the old Lark API. Every method
// other than GET, HEAD and OPTIONS is one: the routes are the extension's, and a write it adds later is gated from the
// start instead of open until someone lists it.
func messagingOutwardWrite(method, p string) bool {
	switch method {
	case http.MethodGet, http.MethodHead, http.MethodOptions:
		return false
	}
	// The path as the mux will route it: "//", "." and ".." do not take a write past the gate.
	if p = path.Clean("/" + p); p == "/api/v1/messaging" {
		return false // the list of sources; nothing to write there
	}
	return strings.HasPrefix(p, "/api/v1/messaging/") || p == "/api/v1/lark" || strings.HasPrefix(p, "/api/v1/lark/")
}

// userDeviceWrite says whether p is one of the user's own signed-in devices with a full credential: a device token the
// store holds, never the hub's token, a pairing code, an extension's token or a scoped, read-only or answer-only one.
func userDeviceWrite(p principal) bool {
	return p.registeredDevice && p.Role == roleFull && p.ID != "" && p.PairHash == "" && p.Extension == ""
}

// refuseMessagingWrite answers 403 when r is an outward messaging write p may not make, and says whether it did.
func refuseMessagingWrite(w http.ResponseWriter, r *http.Request, p principal) bool {
	if !messagingOutwardWrite(r.Method, r.URL.Path) || userDeviceWrite(p) {
		return false
	}
	writeErrCode(w, http.StatusForbidden, codeMessagingWriteNeedsDevice, errMessagingWriteNeedsDevice)
	return true
}
