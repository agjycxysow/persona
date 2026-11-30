package main

import (
	"errors"
	"os"
	"path/filepath"
	"runtime"
	"strings"
	"testing"

	"github.com/nwverse/persona/server/internal/compat"
	"github.com/nwverse/persona/server/internal/identity"
)

func cleanLinkMacServiceEnv(t *testing.T, extraKeys ...string) {
	t.Helper()
	currentHome, legacyHome := compat.EnvNames("PERSONA_HOME")
	keys := append([]string{"HOME", "USERPROFILE", "XDG_CONFIG_HOME", "PATH", currentHome, legacyHome}, extraKeys...)
	for _, key := range keys {
		t.Setenv(key, "")
		if err := os.Unsetenv(key); err != nil {
			t.Fatal(err)
		}
	}
}

func TestParseRunArgs(t *testing.T) {
	for _, tc := range []struct {
		args       []string
		parent     bool
		macService bool
		logPath    string
	}{
		{nil, false, false, ""},
		{[]string{"--mac-service"}, false, true, ""},
		{[]string{"--parent", "--mac-service"}, true, true, ""},
		{[]string{"--mac-service", "--log", "/tmp/link.log"}, false, true, "/tmp/link.log"},
		{[]string{"--mac-service", "--log=/tmp/link.log"}, false, true, "/tmp/link.log"},
	} {
		parent, macService, logPath, err := parseRunArgs(tc.args)
		if err != nil || parent != tc.parent || macService != tc.macService || logPath != tc.logPath {
			t.Errorf("%q: (%v, %v, %q, %v)", tc.args, parent, macService, logPath, err)
		}
	}
	for _, bad := range [][]string{
		{"--mac-service", "--mac-service"},
		{"--mac-service", "--unknown"},
		{"--log"},
	} {
		if _, _, _, err := parseRunArgs(bad); err == nil {
			t.Errorf("expected error for %q", bad)
		}
	}
	if _, _, _, err := parseRunArgs([]string{"--mac-service", "--unknown"}); !errors.Is(err, errUsage) {
		t.Fatalf("expected errUsage, got %v", err)
	}
}

func TestPrepareMacServiceRunRejectsNonDarwin(t *testing.T) {
	if _, err := prepareMacServiceRun("linux", ""); err == nil || !strings.Contains(err.Error(), "macOS") {
		t.Fatalf("expected macOS-only error, got %v", err)
	}
	if _, err := prepareMacServiceRun("windows", ""); err == nil || !strings.Contains(err.Error(), "macOS") {
		t.Fatalf("expected macOS-only error, got %v", err)
	}
}

func TestPrepareMacServiceRunAppliesProfileAndSetsRotatingLogPath(t *testing.T) {
	if runtime.GOOS == "windows" {
		t.Skip("POSIX mac-service paths")
	}
	home := t.TempDir()
	cleanLinkMacServiceEnv(t, "LINK_MAC_SERVICE_TEST")
	t.Setenv("HOME", home)
	t.Setenv("PATH", "/usr/bin:/bin")

	personaHome := filepath.Join(home, ".persona-link-service")
	prof, err := identity.NewMacServiceProfile(personaHome, "/opt/link/bin", map[string]string{
		"LINK_MAC_SERVICE_TEST": "configured",
	})
	if err != nil {
		t.Fatal(err)
	}
	if err := identity.WriteMacServiceProfile(identity.MacServiceProfilePath(home), prof); err != nil {
		t.Fatal(err)
	}

	logPath, err := prepareMacServiceRun("darwin", "")
	if err != nil {
		t.Fatalf("prepareMacServiceRun: %v", err)
	}
	wantLog := filepath.Join(personaHome, "link.log")
	if logPath != wantLog {
		t.Fatalf("logPath = %q, want %q", logPath, wantLog)
	}
	if identity.Getenv("PERSONA_HOME") != personaHome {
		t.Fatalf("PERSONA_HOME = %q, want %q", identity.Getenv("PERSONA_HOME"), personaHome)
	}
	if os.Getenv("LINK_MAC_SERVICE_TEST") != "configured" {
		t.Fatalf("LINK_MAC_SERVICE_TEST = %q", os.Getenv("LINK_MAC_SERVICE_TEST"))
	}
	gotPATH := os.Getenv("PATH")
	for _, wantPart := range []string{"/opt/link/bin", "/opt/homebrew/bin", "/usr/local/bin", filepath.Join(home, ".local", "bin")} {
		if !strings.Contains(gotPATH, wantPart) {
			t.Fatalf("PATH %q missing %q", gotPATH, wantPart)
		}
	}

	// Explicit --log overrides default <PERSONA_HOME>/link.log while still applying the profile.
	explicitLog := filepath.Join(t.TempDir(), "custom.log")
	gotExplicit, err := prepareMacServiceRun("darwin", explicitLog)
	if err != nil || gotExplicit != explicitLog {
		t.Fatalf("explicit log: got=%q err=%v", gotExplicit, err)
	}

	// Verify rotating log at <PERSONA_HOME>/link.log.
	if err := os.MkdirAll(filepath.Dir(logPath), 0o700); err != nil {
		t.Fatal(err)
	}
	r, err := openRotating(logPath, 60)
	if err != nil {
		t.Fatal(err)
	}
	line := strings.Repeat("z", 39) + "\n"
	if _, err := r.Write([]byte(line)); err != nil {
		t.Fatal(err)
	}
	if _, err := r.Write([]byte(line)); err != nil {
		t.Fatal(err)
	}
	r.Close()
	if _, err := os.Stat(logPath + ".1"); err != nil {
		t.Fatalf("expected rotated %s.1: %v", logPath, err)
	}
}

func TestPrepareMacServiceRunFailsOnInvalidProfile(t *testing.T) {
	if runtime.GOOS == "windows" {
		t.Skip("POSIX mac-service paths")
	}
	home := t.TempDir()
	cleanLinkMacServiceEnv(t)
	t.Setenv("HOME", home)
	profilePath := identity.MacServiceProfilePath(home)
	if err := os.MkdirAll(filepath.Dir(profilePath), 0o700); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(profilePath, []byte(`{"persona_home":"../escape"}`), 0o600); err != nil {
		t.Fatal(err)
	}
	if _, err := prepareMacServiceRun("darwin", ""); err == nil {
		t.Fatal("expected error for invalid mac-service.json")
	}
}
