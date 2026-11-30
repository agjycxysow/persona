package nodecmd

import (
	"errors"
	"os"
	"path/filepath"
	"runtime"
	"sync"

	"github.com/nwverse/persona/server/internal/identity"
)

const nodeMacLogMax = 10 << 20

type rotatingNodeLog struct {
	mu   sync.Mutex
	path string
	max  int64
	f    *os.File
	size int64
}

func openRotatingNodeLog(logPath string, max int64) (*rotatingNodeLog, error) {
	if err := os.MkdirAll(filepath.Dir(logPath), 0o700); err != nil {
		return nil, err
	}
	r := &rotatingNodeLog{path: logPath, max: max}
	if err := r.open(); err != nil {
		return nil, err
	}
	return r, nil
}

func (r *rotatingNodeLog) open() error {
	f, err := os.OpenFile(r.path, os.O_CREATE|os.O_WRONLY|os.O_APPEND, 0o600)
	if err != nil {
		return err
	}
	fi, err := f.Stat()
	if err != nil {
		_ = f.Close()
		return err
	}
	r.f, r.size = f, fi.Size()
	return nil
}

func (r *rotatingNodeLog) Write(p []byte) (int, error) {
	r.mu.Lock()
	defer r.mu.Unlock()
	if r.f == nil {
		return 0, os.ErrClosed
	}
	if r.size > 0 && r.max > 0 && r.size+int64(len(p)) > r.max {
		_ = r.f.Close()
		r.f = nil
		_ = os.Rename(r.path, r.path+".1")
		if err := r.open(); err != nil {
			return 0, err
		}
	}
	n, err := r.f.Write(p)
	r.size += int64(n)
	return n, err
}

func (r *rotatingNodeLog) Close() error {
	r.mu.Lock()
	defer r.mu.Unlock()
	if r.f == nil {
		return nil
	}
	err := r.f.Close()
	r.f = nil
	return err
}

func initMacServiceResident() (*rotatingNodeLog, error) {
	return initMacServiceResidentForOS(runtime.GOOS, nodeMacLogMax)
}

func initMacServiceResidentForOS(goos string, maxBytes int64) (*rotatingNodeLog, error) {
	if goos != "darwin" {
		return nil, errors.New("--mac-service is only supported on macOS")
	}
	personaHome, err := identity.ApplyMacServiceProfile()
	if err != nil {
		return nil, err
	}
	return openRotatingNodeLog(filepath.Join(personaHome, "node-attach.log"), maxBytes)
}
