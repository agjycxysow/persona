//go:build !windows

package update

import (
	"context"
	"errors"
	"os"
	"path/filepath"
	"testing"

	"github.com/nwverse/persona/server/internal/i18n"
)

// fakePython writes an interpreter stand-in that answers the version probe
// with the given exit status.
func fakePython(t *testing.T, dir, name string, status int) string {
	t.Helper()
	path := filepath.Join(dir, name)
	script := "#!/bin/sh\nexit " + map[int]string{0: "0", 1: "1"}[status] + "\n"
	if err := os.WriteFile(path, []byte(script), 0o755); err != nil {
		t.Fatal(err)
	}
	return path
}

func TestDevelopmentPythonSkipsAnOldPython3(t *testing.T) {
	dir := t.TempDir()
	fakePython(t, dir, "python3", 1) // too old: the probe fails
	want := fakePython(t, dir, "python3.12", 0)
	fakePython(t, dir, "python3.11", 0)
	t.Setenv("PATH", dir)
	got, err := developmentPython(context.Background())
	if err != nil || got != want {
		t.Fatalf("developmentPython() = %q, %v; want %q", got, err, want)
	}
}

func TestDevelopmentPythonPrefersAWorkingPython3(t *testing.T) {
	dir := t.TempDir()
	want := fakePython(t, dir, "python3", 0)
	fakePython(t, dir, "python3.13", 0)
	t.Setenv("PATH", dir)
	got, err := developmentPython(context.Background())
	if err != nil || got != want {
		t.Fatalf("developmentPython() = %q, %v; want %q", got, err, want)
	}
}

func TestDevelopmentPythonNamesTheRequirement(t *testing.T) {
	dir := t.TempDir()
	fakePython(t, dir, "python3", 1)
	t.Setenv("PATH", dir)
	_, err := developmentPython(context.Background())
	var m *i18n.Message
	if !errors.As(err, &m) || m.Key != "hub-selfupdate.err_development_python" {
		t.Fatalf("developmentPython() error = %v; want err_development_python", err)
	}
}

func TestDevelopmentRequestLogsAMissingPython(t *testing.T) {
	t.Setenv("PATH", t.TempDir())
	dir := t.TempDir()
	var out struct{}
	err := DevelopmentRequest(context.Background(), &DevelopmentConfig{}, dir, "resolve", nil, &out, nil, nil)
	var m *i18n.Message
	if !errors.As(err, &m) || m.Key != "hub-selfupdate.err_development_python" {
		t.Fatalf("DevelopmentRequest() error = %v; want err_development_python", err)
	}
	log, _ := os.ReadFile(filepath.Join(dir, "resolve.log"))
	if len(log) == 0 {
		t.Fatal("resolve.log does not say why the helper did not start")
	}
}
