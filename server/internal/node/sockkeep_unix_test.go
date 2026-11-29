//go:build unix

package node

import (
	"bufio"
	"context"
	"fmt"
	"net"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"golang.org/x/sys/unix"

	"github.com/nwverse/persona/server/internal/nodeclient"
	"github.com/nwverse/persona/server/internal/osproc"
)

// isolateKept gives a test a registry of kept sockets of its own, and closes what it kept when it ends.
func isolateKept(t *testing.T, on bool) {
	t.Helper()
	kept.mu.Lock()
	prevOn, prevSocks := kept.on, kept.socks
	kept.on, kept.socks = on, map[string]*keptSocket{}
	kept.mu.Unlock()
	t.Cleanup(func() {
		kept.mu.Lock()
		socks := kept.socks
		kept.on, kept.socks = prevOn, prevSocks
		kept.mu.Unlock()
		for _, k := range socks {
			k.close()
		}
	})
}

// bindKept binds path the way listenOnce does when nothing is kept there yet.
func bindKept(t *testing.T, path string) net.Listener {
	t.Helper()
	if _, _, ok := keptView(path); ok {
		t.Fatalf("%s is already kept", path)
	}
	if err := os.MkdirAll(filepath.Dir(path), 0o700); err != nil {
		t.Fatal(err)
	}
	_ = os.Remove(path)
	raw, err := osproc.Listen("unix", path)
	if err != nil {
		t.Fatal(err)
	}
	raw.(*osproc.UnixListener).SetUnlinkOnClose(false)
	fi, err := os.Stat(path)
	if err != nil {
		t.Fatal(err)
	}
	return keepListener(path, raw, fi)
}

func sendLine(t *testing.T, path, line string) net.Conn {
	t.Helper()
	c, err := net.DialTimeout("unix", path, time.Second)
	if err != nil {
		t.Fatalf("dial %s: %v (refused while no owner accepts)", path, err)
	}
	if _, err := c.Write([]byte(line + "\n")); err != nil {
		t.Fatal(err)
	}
	return c
}

func acceptLine(t *testing.T, ln net.Listener) string {
	t.Helper()
	type res struct {
		line string
		err  error
	}
	got := make(chan res, 1)
	go func() {
		c, err := ln.Accept()
		if err != nil {
			got <- res{err: err}
			return
		}
		defer c.Close()
		_ = c.SetDeadline(time.Now().Add(2 * time.Second))
		l, err := bufio.NewReader(c).ReadString('\n')
		got <- res{l, err}
	}()
	select {
	case r := <-got:
		if r.err != nil {
			t.Fatalf("accept: %v", r.err)
		}
		return r.line
	case <-time.After(5 * time.Second):
		t.Fatal("nothing accepted")
		return ""
	}
}

// One socket serves every owner in turn: a connection that comes while nobody accepts waits for the next owner, and
// the file at the path never changes.
func TestKeptSocketQueuesBetweenOwners(t *testing.T) {
	isolateKept(t, true)
	path := filepath.Join(shortHome(t), "k.sock")
	first := bindKept(t, path)
	before, _ := os.Stat(path)
	c1 := sendLine(t, path, "one")
	defer c1.Close()
	if got := acceptLine(t, first); got != "one\n" {
		t.Fatalf("first owner read %q", got)
	}
	if err := first.Close(); err != nil {
		t.Fatal(err)
	}
	if _, err := first.Accept(); err == nil {
		t.Fatal("a closed view still accepts")
	}
	c2 := sendLine(t, path, "two") // between owners
	defer c2.Close()
	next, fi, ok := keptView(path)
	if !ok {
		t.Fatal("the kept socket was not offered to the next owner")
	}
	after, _ := os.Stat(path)
	if !os.SameFile(before, after) || !os.SameFile(fi, before) {
		t.Fatal("the socket file was replaced")
	}
	if got := acceptLine(t, next); got != "two\n" {
		t.Fatalf("next owner read %q", got)
	}
	next.Close()
}

// A file that went or was replaced is not kept: the caller binds anew, which replaces (and closes) the old socket.
func TestKeptSocketIsReboundWhenItsFileGoes(t *testing.T) {
	isolateKept(t, true)
	path := filepath.Join(shortHome(t), "k.sock")
	old := bindKept(t, path)
	_ = os.Remove(path)
	if _, _, ok := keptView(path); ok {
		t.Fatal("a vanished socket file is still offered")
	}
	fresh := bindKept(t, path)
	if _, err := old.Accept(); err == nil {
		t.Fatal("the replaced socket still accepts")
	}
	c := sendLine(t, path, "x")
	defer c.Close()
	if got := acceptLine(t, fresh); got != "x\n" {
		t.Fatalf("read %q", got)
	}
}

// Without retention (a node serving by itself, or a process that never turned it on) listeners are the plain ones.
func TestWithoutRetentionListenersArePlain(t *testing.T) {
	isolateKept(t, false)
	path := filepath.Join(shortHome(t), "k.sock")
	ln := bindKept(t, path)
	defer ln.Close()
	if _, ok := ln.(*osproc.UnixListener); !ok {
		t.Fatalf("listener %T", ln)
	}
	if _, _, ok := keptView(path); ok {
		t.Fatal("a socket was kept without retention")
	}
}

// A view closed while it waits returns promptly, and the socket stays for the next.
func TestClosingAViewEndsItsAccept(t *testing.T) {
	isolateKept(t, true)
	path := filepath.Join(shortHome(t), "k.sock")
	v := bindKept(t, path)
	done := make(chan error, 1)
	go func() { _, err := v.Accept(); done <- err }()
	waitAccepting(t, v)
	v.Close()
	select {
	case err := <-done:
		if err == nil {
			t.Fatal("accepted after close")
		}
	case <-time.After(2 * keptPoll):
		t.Fatal("a closed view kept waiting")
	}
	if _, _, ok := keptView(path); !ok {
		t.Fatal("closing a view closed the socket")
	}
}

// waitAccepting waits until v is in the socket's Accept.
func waitAccepting(t *testing.T, v net.Listener) {
	t.Helper()
	k := v.(*keptListenerView).k
	waitFor(t, "a view accepting", func() bool {
		if k.accept.TryLock() {
			k.accept.Unlock()
			return false
		}
		return true
	})
}

// dupForExec duplicates f's descriptor as exec would hand it on (the old os.File must not own the new number).
func dupForExec(t *testing.T, f *os.File) int {
	t.Helper()
	fd, err := unix.FcntlInt(f.Fd(), unix.F_DUPFD_CLOEXEC, 3)
	if err != nil {
		t.Fatal(err)
	}
	return fd
}

// An in-place exec keeps node.sock and runtime.sock listening: a hook and a runtime call that arrive while the node
// execs wait in the sockets' backlogs and the next image, which adopts the same sockets, answers them. No path is
// unlinked or rebound on the way.
func TestResidentExecHandsOverNodeAndRuntimeSockets(t *testing.T) {
	shortHome(t)
	isolateKept(t, true)
	transport, err := OpenResidentTransport()
	if err != nil {
		t.Fatal(err)
	}
	defer transport.Close()
	hookPath, runtimePath := nodeclient.SocketPath(), RuntimeSocketPath()
	hookLn, rtLn := bindKept(t, hookPath), bindKept(t, runtimePath)
	hookBefore, _ := os.Stat(hookPath)
	rtBefore, _ := os.Stat(runtimePath)

	files, err := transport.PrepareExec(true)
	if err != nil {
		t.Fatal(err)
	}
	defer files.Close()
	if files.sockets[0] == nil || files.sockets[1] == nil {
		t.Fatalf("sockets not prepared: %v", files.sockets)
	}
	env := files.handoverEnv([]string{"KEEP=1", residentSocketsEnv + "=stale"})
	var socketsTicket string
	for _, e := range env {
		if v, ok := strings.CutPrefix(e, residentSocketsEnv+"="); ok {
			if socketsTicket != "" {
				t.Fatal("two socket tickets")
			}
			socketsTicket = v
		}
	}
	if socketsTicket != fmt.Sprintf("%d:%d:%d", os.Getpid(), files.sockets[0].Fd(), files.sockets[1].Fd()) {
		t.Fatalf("ticket %q", socketsTicket)
	}

	// The old image stops serving: its views close and its process (here: its registry) is gone.
	hookLn.Close()
	rtLn.Close()
	hook := sendLine(t, hookPath, `{"kind":"hook"}`)
	defer hook.Close()
	call := sendLine(t, runtimePath, `{"method":"runtime.call"}`)
	defer call.Close()
	transport.Listener.Close()
	kept.mu.Lock()
	kept.socks = map[string]*keptSocket{} // the new image starts with nothing kept
	kept.on = false
	kept.mu.Unlock()

	t.Setenv(residentHandoverEnv, fmt.Sprintf("%d:%d:%d", os.Getpid(), dupForExec(t, files.listener), dupForExec(t, files.lock)))
	t.Setenv(residentSocketsEnv, fmt.Sprintf("%d:%d:%d", os.Getpid(), dupForExec(t, files.sockets[0]), dupForExec(t, files.sockets[1])))
	next, err := OpenResidentTransport()
	if err != nil {
		t.Fatal(err)
	}
	defer next.Close()
	if os.Getenv(residentSocketsEnv) != "" {
		t.Fatal("the socket ticket would reach later children")
	}
	for path, before := range map[string]os.FileInfo{hookPath: hookBefore, runtimePath: rtBefore} {
		if after, err := os.Stat(path); err != nil || !os.SameFile(before, after) {
			t.Fatalf("%s was replaced instead of handed over", path)
		}
	}
	hv, _, ok := keptView(hookPath)
	if !ok {
		t.Fatal("node.sock was not adopted")
	}
	rv, _, ok := keptView(runtimePath)
	if !ok {
		t.Fatal("runtime.sock was not adopted")
	}
	if got := acceptLine(t, hv); got != `{"kind":"hook"}`+"\n" {
		t.Fatalf("hook queued across exec read %q", got)
	}
	if got := acceptLine(t, rv); got != `{"method":"runtime.call"}`+"\n" {
		t.Fatalf("runtime call queued across exec read %q", got)
	}
}

// An image that cannot take the sockets (socket_handover not reported) is handed none: its ticket is the old one.
func TestSocketsAreNotHandedToAnImageWithoutSupport(t *testing.T) {
	shortHome(t)
	isolateKept(t, true)
	transport, err := OpenResidentTransport()
	if err != nil {
		t.Fatal(err)
	}
	defer transport.Close()
	ln := bindKept(t, nodeclient.SocketPath())
	defer ln.Close()
	files, err := transport.PrepareExec(false)
	if err != nil {
		t.Fatal(err)
	}
	defer files.Close()
	if files.sockets[0] != nil || files.sockets[1] != nil {
		t.Fatal("sockets prepared for an image that cannot take them")
	}
	for _, e := range files.handoverEnv(nil) {
		if _, ok := strings.CutPrefix(e, residentSocketsEnv+"="); ok {
			t.Fatalf("socket ticket for an older image: %s", e)
		}
	}
}

// An older image's ticket (listener and lock only) still starts a new image, which binds its sockets anew; a socket
// ticket that does not check out (another process's, malformed) is dropped without stopping the start.
func TestHandoverWithoutOrWithABadSocketTicketStillStarts(t *testing.T) {
	for name, sockets := range map[string]string{
		"older image": "",
		"other pid":   fmt.Sprintf("%d:7:8", os.Getpid()+1),
		"malformed":   "x:y",
		"low fds":     fmt.Sprintf("%d:1:2", os.Getpid()),
	} {
		t.Run(name, func(t *testing.T) {
			shortHome(t)
			isolateKept(t, false)
			transport, err := OpenResidentTransport()
			if err != nil {
				t.Fatal(err)
			}
			files, err := transport.PrepareExec(true)
			if err != nil {
				t.Fatal(err)
			}
			defer files.Close()
			transport.Listener.Close()
			t.Setenv(residentHandoverEnv, fmt.Sprintf("%d:%d:%d", os.Getpid(), dupForExec(t, files.listener), dupForExec(t, files.lock)))
			if sockets != "" {
				t.Setenv(residentSocketsEnv, sockets)
			}
			next, err := OpenResidentTransport()
			if err != nil {
				t.Fatalf("start refused: %v", err)
			}
			defer next.Close()
			if _, _, ok := keptView(nodeclient.SocketPath()); ok {
				t.Fatal("a socket was adopted from a bad ticket")
			}
			if os.Getenv(residentSocketsEnv) != "" {
				t.Fatal("the socket ticket would reach later children")
			}
		})
	}
}

// A Node and standby share node.sock's kept socket: the Node takes the one standby served, and a hook that arrives as
// the Node goes away waits for standby instead of being refused.
func TestNodeAndStandbyShareTheKeptHookSocket(t *testing.T) {
	shortHome(t)
	isolateKept(t, true)
	path := nodeclient.SocketPath()
	sb := newStandby(nil, t.Logf)
	sb.want()
	if !sb.listening() {
		t.Fatal("standby does not listen")
	}
	before, _ := os.Stat(path)
	sb.unwant()
	n, _ := testNode(t)
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	ln, err := n.listenOnce(ctx)
	if err != nil {
		t.Fatal(err)
	}
	if _, ok := ln.(*keptListenerView); !ok {
		t.Fatalf("the Node bound its own socket (%T)", ln)
	}
	if after, _ := os.Stat(path); !os.SameFile(before, after) {
		t.Fatal("the Node replaced standby's socket")
	}
	if why := n.sockGone(); why != "" {
		t.Fatalf("the Node thinks its socket %s", why)
	}
	cancel()
	ln.Close()                                // as the ctx's goroutine does; something it accepts from now on is left for the next owner
	c := sendLine(t, path, `{"kind":"ping"}`) // between the Node and standby
	defer c.Close()
	sb.want()
	defer sb.unwant()
	_ = c.SetDeadline(time.Now().Add(3 * time.Second))
	line, err := bufio.NewReader(c).ReadString('\n')
	if err != nil || len(line) < 2 {
		t.Fatalf("hook queued between owners got %q, %v", line, err)
	}
}

// An exec that fails gives the sockets back: views accept again, and their Accept still ends at its deadline (the
// handover's Fd calls left the sockets non-blocking again).
func TestFailedExecGivesTheKeptSocketsBack(t *testing.T) {
	shortHome(t)
	isolateKept(t, true)
	transport, err := OpenResidentTransport()
	if err != nil {
		t.Fatal(err)
	}
	defer transport.Close()
	path := nodeclient.SocketPath()
	v := bindKept(t, path)
	files, err := transport.PrepareExec(true)
	if err != nil {
		t.Fatal(err)
	}
	defer files.Close()
	if err := files.Exec(filepath.Join(t.TempDir(), "missing"), []string{"missing"}, nil); err == nil {
		t.Fatal("exec of a missing file succeeded")
	}
	closed := make(chan error, 1)
	go func() { _, err := v.Accept(); closed <- err }()
	waitAccepting(t, v)
	v.Close()
	select {
	case <-closed:
	case <-time.After(3 * keptPoll):
		t.Fatal("an Accept after the failed exec never looked at its deadline (blocking socket)")
	}
	next, _, ok := keptView(path)
	if !ok {
		t.Fatal("the socket was lost with the failed exec")
	}
	c := sendLine(t, path, "after")
	defer c.Close()
	if got := acceptLine(t, next); got != "after\n" {
		t.Fatalf("read %q", got)
	}
}
