package connectorwire

import "context"

// ChatTitleReader is an optional read-only interface implemented by connectors
// that can resolve a human-readable display name for a chat/target ID (for
// example, to show a readable chat name on an outbound approval card).
// Like RefActions it is not a declared manifest capability; the hub discovers
// it with ChatTitleReaderOf. Implementations must never perform writes.
type ChatTitleReader interface {
	ChatTitle(ctx context.Context, target string) (string, error)
}

// ChatTitleReaderOf returns c as a ChatTitleReader when it implements it.
// A proxy (a program's connector, which implements every interface) does not
// opt into this built-in lookup unless explicitly wired in the future.
func ChatTitleReaderOf(c Connector) (ChatTitleReader, bool) {
	if c == nil || c.Manifest().Proxy {
		return nil, false
	}
	r, ok := c.(ChatTitleReader)
	return r, ok
}
