package node

import (
	"time"

	"github.com/nwverse/persona/server/internal/nodeclient"
)

// MarkRestart leaves the restart mark (nodeclient/restartmark.go) for a resident node about to exit and start again
// as a new process, without handing its sockets over: hooks that dial meanwhile wait a few seconds for it.
func MarkRestart() error { return nodeclient.WriteRestartMark(time.Now()) }

// clearRestartMark: a node listens on node.sock again.
func clearRestartMark() { nodeclient.ClearRestartMark() }
