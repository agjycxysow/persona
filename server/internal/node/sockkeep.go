package node

import (
	"errors"
	"net"
	"os"
	"sync"
	"time"

	"github.com/nwverse/persona/server/internal/osproc"
)

// Kept sockets (docs/operations/node-update.md "Socket handover"): in a resident node, node.sock and runtime.sock are
// each one listening socket for the life of the process, and through an in-place exec for the next image too. Whoever
// serves the path now (standby, a connection's Node, the runtime host) gets a view of it: closing a view stops that
// owner accepting and leaves the socket listening, so a connection that arrives between owners, or while the node
// execs its replacement, waits in the socket's backlog for the next owner instead of being refused. A process that
// never turned retention on (a `node --stdio` serving by itself, tests) listens exactly as before.

// keptPoll bounds how long a view holds the socket's one Accept before it looks whether it was closed.
const keptPoll = 250 * time.Millisecond

type keptSocket struct {
	path string
	ln   *osproc.UnixListener
	file os.FileInfo // the socket file at path ln listens on

	accept  sync.Mutex // one Accept at a time, across every view
	mu      sync.Mutex // pending, closed
	pending []net.Conn // accepted for a view that was closed meanwhile: the next Accept of any view takes them
	closed  bool
}

var kept struct {
	mu    sync.Mutex
	on    bool
	socks map[string]*keptSocket
}

// RetainSockets turns kept sockets on for this process: a resident node does it before it serves (nodecmd).
func RetainSockets() {
	kept.mu.Lock()
	kept.on = true
	if kept.socks == nil {
		kept.socks = map[string]*keptSocket{}
	}
	kept.mu.Unlock()
}

// keptView is a view of the socket kept for path, and its file, when this process keeps one and the file at path is
// still the one it listens on. false: listen as before (and hand the listener to keepListener).
func keptView(path string) (net.Listener, os.FileInfo, bool) {
	kept.mu.Lock()
	k := kept.socks[path]
	kept.mu.Unlock()
	if k == nil {
		return nil, nil, false
	}
	fi, err := os.Stat(path)
	k.mu.Lock()
	closed := k.closed
	k.mu.Unlock()
	if err != nil || closed || !os.SameFile(fi, k.file) {
		return nil, nil, false // gone or replaced: the caller binds a new one, which replaces this one
	}
	return k.view(), k.file, true
}

// keepListener makes ln, just bound at path (file fi), the socket kept for path, and returns a view of it; the one kept
// before (its file was gone or replaced) is closed. Without retention it returns ln itself.
func keepListener(path string, ln net.Listener, fi os.FileInfo) net.Listener {
	ul, ok := ln.(*osproc.UnixListener)
	kept.mu.Lock()
	if !kept.on || !ok || fi == nil {
		kept.mu.Unlock()
		return ln
	}
	k := &keptSocket{path: path, ln: ul, file: fi}
	old := kept.socks[path]
	kept.socks[path] = k
	kept.mu.Unlock()
	if old != nil {
		old.close()
	}
	return k.view()
}

// adoptKept makes an inherited listener (an exec's handover) the socket kept for path. It is refused unless it
// listens on path and a socket file is there.
func adoptKept(path string, ln net.Listener) error {
	ul, ok := ln.(*osproc.UnixListener)
	if !ok {
		return errors.New("not a unix listener")
	}
	if a, ok := ul.Addr().(*net.UnixAddr); !ok || a.Name != path {
		return errors.New("listener is for another path")
	}
	fi, err := os.Stat(path)
	if err != nil || fi.Mode()&os.ModeSocket == 0 {
		return errors.New("no socket file at the path")
	}
	ul.SetUnlinkOnClose(false)
	RetainSockets()
	if keepListener(path, ul, fi) == ln {
		return errors.New("retention is off")
	}
	return nil
}

// keptListeners are the sockets kept now, by path, for an exec to hand over.
func keptListeners() map[string]*osproc.UnixListener {
	kept.mu.Lock()
	defer kept.mu.Unlock()
	out := map[string]*osproc.UnixListener{}
	for p, k := range kept.socks {
		k.mu.Lock()
		if !k.closed {
			out[p] = k.ln
		}
		k.mu.Unlock()
	}
	return out
}

// quiesceKept stops every view accepting (it waits for an Accept in progress, at most keptPoll) and closes what was
// accepted for nobody, so what arrives from now on stays in the backlogs for the image an exec starts. release undoes
// it, for an exec that failed.
func quiesceKept() (release func()) {
	kept.mu.Lock()
	socks := make([]*keptSocket, 0, len(kept.socks))
	for _, k := range kept.socks {
		socks = append(socks, k)
	}
	kept.mu.Unlock()
	for _, k := range socks {
		k.accept.Lock()
		k.mu.Lock()
		for _, c := range k.pending {
			_ = c.Close() // the client sees the node go away, as a resuming hook expects
		}
		k.pending = nil
		k.mu.Unlock()
	}
	return func() {
		for _, k := range socks {
			k.accept.Unlock()
		}
	}
}

func (k *keptSocket) close() {
	k.mu.Lock()
	if k.closed {
		k.mu.Unlock()
		return
	}
	k.closed = true
	pending := k.pending
	k.pending = nil
	k.mu.Unlock()
	for _, c := range pending {
		_ = c.Close()
	}
	_ = k.ln.Close()
}

func (k *keptSocket) view() *keptListenerView {
	return &keptListenerView{k: k, done: make(chan struct{})}
}

// keptListenerView is one owner's listener on a kept socket.
type keptListenerView struct {
	k    *keptSocket
	once sync.Once
	done chan struct{}
}

func (v *keptListenerView) isClosed() bool {
	select {
	case <-v.done:
		return true
	default:
		return false
	}
}

func (v *keptListenerView) Accept() (net.Conn, error) {
	k := v.k
	for {
		if v.isClosed() {
			return nil, net.ErrClosed
		}
		k.mu.Lock()
		if k.closed {
			k.mu.Unlock()
			return nil, net.ErrClosed
		}
		if len(k.pending) > 0 {
			c := k.pending[0]
			k.pending = k.pending[1:]
			k.mu.Unlock()
			return c, nil
		}
		k.mu.Unlock()
		k.accept.Lock()
		if v.isClosed() {
			k.accept.Unlock()
			return nil, net.ErrClosed
		}
		_ = k.ln.SetDeadline(time.Now().Add(keptPoll))
		c, err := k.ln.Accept()
		k.accept.Unlock()
		if err == nil {
			if v.isClosed() {
				k.mu.Lock()
				if k.closed {
					k.mu.Unlock()
					_ = c.Close()
				} else {
					k.pending = append(k.pending, c) // for the next owner
					k.mu.Unlock()
				}
				return nil, net.ErrClosed
			}
			return c, nil
		}
		if errors.Is(err, os.ErrDeadlineExceeded) {
			continue
		}
		return nil, err
	}
}

// Close stops this view; the socket keeps listening for the next one.
func (v *keptListenerView) Close() error {
	v.once.Do(func() { close(v.done) })
	return nil
}

func (v *keptListenerView) Addr() net.Addr { return v.k.ln.Addr() }
