package nodecmd

import (
	"os"
	"path/filepath"
	"runtime"
	"strings"
	"testing"

	"github.com/nwverse/persona/server/internal/compat"
	"github.com/nwverse/persona/server/internal/identity"
)

func cleanNodeMacServiceEnv(t *testing.T, extraKeys ...string) {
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

func TestInitMacServiceResidentRejectsNonDarwin(t *testing.T) {
	if _, err := initMacServiceResidentForOS("linux", nodeMacLogMax); err == nil || !strings.Contains(err.Error(), "macOS") {
		t.Fatalf("expected macOS-only error, got %v", err)
	}
	if _, err := initMacServiceResidentForOS("windows", nodeMacLogMax); err == nil || !strings.Contains(err.Error(), "macOS") {
		t.Fatalf("expected macOS-only error, got %v", err)
	}
}

func TestInitMacServiceResidentAppliesProfileAndRotatesLog(t *testing.T) {
	if runtime.GOOS == "windows" {
		t.Skip("POSIX mac-service paths")
	}
	home := t.TempDir()
	cleanNodeMacServiceEnv(t, "NODE_MAC_SERVICE_TEST")
	t.Setenv("HOME", home)
	t.Setenv("PATH", "/usr/bin:/bin")

	personaHome := filepath.Join(home, ".persona-service")
	prof, err := identity.NewMacServiceProfile(personaHome, "/opt/node/bin", map[string]string{
		"NODE_MAC_SERVICE_TEST": "applied",
	})
	if err != nil {
		t.Fatal(err)
	}
	if err := identity.WriteMacServiceProfile(identity.MacServiceProfilePath(home), prof); err != nil {
		t.Fatal(err)
	}

	rotLog, err := initMacServiceResidentForOS("darwin", 100)
	if err != nil {
		t.Fatalf("initMacServiceResidentForOS: %v", err)
	}
	defer rotLog.Close()

	if identity.Getenv("PERSONA_HOME") != personaHome {
		t.Fatalf("PERSONA_HOME = %q, want %q", identity.Getenv("PERSONA_HOME"), personaHome)
	}
	if os.Getenv("NODE_MAC_SERVICE_TEST") != "applied" {
		t.Fatalf("NODE_MAC_SERVICE_TEST = %q", os.Getenv("NODE_MAC_SERVICE_TEST"))
	}
	gotPATH := os.Getenv("PATH")
	for _, wantPart := range []string{"/opt/node/bin", "/opt/homebrew/bin", "/usr/local/bin", filepath.Join(home, ".local", "bin")} {
		if !strings.Contains(gotPATH, wantPart) {
			t.Fatalf("PATH %q missing %q", gotPATH, wantPart)
		}
	}

	logPath := filepath.Join(personaHome, "node-attach.log")
	st, err := os.Stat(logPath)
	if err != nil {
		t.Fatalf("log stat: %v", err)
	}
	if st.Mode().Perm() != 0o600 {
		t.Fatalf("log perm = %o, want 0600", st.Mode().Perm())
	}

	line := strings.Repeat("a", 39) + "\n" // 40 bytes
	for range 5 {
		if _, err := rotLog.Write([]byte(line)); err != nil {
			t.Fatalf("Write: %v", err)
		}
	}
	if err := rotLog.Close(); err != nil {
		t.Fatalf("Close: %v", err)
	}

	cur, err := os.ReadFile(logPath)
	if err != nil {
		t.Fatal(err)
	}
	old, err := os.ReadFile(logPath + ".1")
	if err != nil {
		t.Fatal(err)
	}
	if len(old) != 80 || len(cur) != 40 {
		t.Fatalf("current=%d bytes, old=%d bytes; want 40 and 80", len(cur), len(old))
	}

	reopened, err := openRotatingNodeLog(logPath, 30)
	if err != nil {
		t.Fatal(err)
	}
	if _, err := reopened.Write([]byte(line)); err != nil {
		t.Fatal(err)
	}
	if err := reopened.Close(); err != nil {
		t.Fatal(err)
	}
	if after, err := os.ReadFile(logPath); err != nil || len(after) != 40 {
		t.Fatalf("after reopen write: len=%d err=%v", len(after), err)
	}
}

func TestInitMacServiceResidentFailsOnCorruptProfile(t *testing.T) {
	if runtime.GOOS == "windows" {
		t.Skip("POSIX mac-service paths")
	}
	home := t.TempDir()
	cleanNodeMacServiceEnv(t)
	t.Setenv("HOME", home)
	profilePath := identity.MacServiceProfilePath(home)
	if err := os.MkdirAll(filepath.Dir(profilePath), 0o700); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(profilePath, []byte(`{"persona_home":"relative"}`), 0o600); err != nil {
		t.Fatal(err)
	}
	if _, err := initMacServiceResidentForOS("darwin", nodeMacLogMax); err == nil {
		t.Fatal("expected error for invalid mac-service.json")
	}
}
