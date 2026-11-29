//go:build !unix

package node

import "errors"

const ResidentHandoverSupported = false

// SocketHandoverSupported: there is no exec here, so nothing to hand over (restartmark.go covers the gap instead).
const SocketHandoverSupported = false

type ResidentFiles struct{}

func inheritedResidentTransport(string) (*ResidentTransport, bool, error) { return nil, false, nil }
func (*ResidentTransport) PrepareExec(bool) (*ResidentFiles, error) {
	return nil, errors.New("resident listener handover requires Unix")
}
func (*ResidentFiles) Close() {}
func (*ResidentFiles) Exec(string, []string, []string) error {
	return errors.New("resident listener handover requires Unix")
}
