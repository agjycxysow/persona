package node

import (
	"os"
	"sync"
	"time"

	"github.com/nwverse/persona/server/internal/proto"
)

// The node process's own identity (node.info's instance, capability node_instance_v1): made once when this process
// image starts, so an in-place exec (resident_transport_unix.go, same PID) or a supervisor restart reports a new id.
// It names the process only and is never stored.

var processStarted = time.Now().UTC()

var processIdentity = sync.OnceValue(func() proto.NodeInstance {
	return newProcessInstance(newUUID(), os.Getpid(), processStarted)
})

// processInstance is this process's instance, a fresh copy for each caller to keep or send.
func processInstance() *proto.NodeInstance {
	i := processIdentity()
	return &i
}

// newProcessInstance is the instance of a process with that id, pid and start time.
func newProcessInstance(id string, pid int, started time.Time) proto.NodeInstance {
	return proto.NodeInstance{ID: proto.NodeInstanceID(id), PID: pid, StartedAt: started.UTC()}
}
