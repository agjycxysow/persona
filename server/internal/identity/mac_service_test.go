package identity

import (
	"errors"
	"os"
	"path/filepath"
	"reflect"
	"runtime"
	"strings"
	"testing"

	"github.com/nwverse/persona/server/internal/compat"
)

func cleanMacServiceTestEnv(t *testing.T, extraKeys ...string) {
	t.Helper()
	cleanRootEnv(t)
	keys := append([]string{"HOME", "USERPROFILE", "XDG_CONFIG_HOME", "PATH"}, extraKeys...)
	for _, key := range keys {
		t.Setenv(key, "")
		if err := os.Unsetenv(key); err != nil {
			t.Fatal(err)
		}
	}
}

func TestMacServiceProfileRoundTripAndPermissions(t *testing.T) {
	home := t.TempDir()
	targetHome := "/Users/example/custom dir/.persona-alt"
	profile, err := NewMacServiceProfile(targetHome+"/", "/opt/custom/bin:/usr/local/bin/", map[string]string{
		"CLAUDE_CONFIG_DIR": "/Users/example/.claude-alt",
		"PERSONA_LANG":      "en",
	})
	if err != nil {
		t.Fatalf("NewMacServiceProfile: %v", err)
	}
	if profile.IsZero() {
		t.Fatal("expected non-zero profile")
	}
	if got := profile.PersonaHome(); got != targetHome {
		t.Fatalf("PersonaHome() = %q, want %q", got, targetHome)
	}
	if got := profile.Path(); got != "/opt/custom/bin:/usr/local/bin" {
		t.Fatalf("Path() = %q", got)
	}

	// Mutating returned env map must not mutate the profile.
	envCopy := profile.Env()
	envCopy["EXTRA"] = "mutated"
	if _, exists := profile.Env()["EXTRA"]; exists {
		t.Fatal("Env() returned shared map instead of clone")
	}

	profilePath := filepath.Join(home, ".config", "persona", "mac-service.json")
	if err := WriteMacServiceProfile(profilePath, profile); err != nil {
		t.Fatalf("WriteMacServiceProfile: %v", err)
	}
	if runtime.GOOS != "windows" {
		st, err := os.Stat(profilePath)
		if err != nil {
			t.Fatal(err)
		}
		if st.Mode().Perm() != 0o600 {
			t.Fatalf("profile mode = %o, want 0600", st.Mode().Perm())
		}
	}
	entries, err := os.ReadDir(filepath.Dir(profilePath))
	if err != nil {
		t.Fatal(err)
	}
	if len(entries) != 1 || entries[0].Name() != "mac-service.json" {
		t.Fatalf("unexpected files left in config dir: %v", entries)
	}

	loaded, err := LoadMacServiceProfile(profilePath)
	if err != nil {
		t.Fatalf("LoadMacServiceProfile: %v", err)
	}
	if loaded.PersonaHome() != profile.PersonaHome() || loaded.Path() != profile.Path() || !reflect.DeepEqual(loaded.Env(), profile.Env()) {
		t.Fatalf("loaded = %+v, want %+v", loaded, profile)
	}
}

func TestMacServiceProfileValidationRejectsUnsafeValues(t *testing.T) {
	validHome := "/Users/example/.persona-alt"
	for _, badHome := range []string{
		"",
		"   ",
		"relative/path",
		"./relative",
		"../escape",
		"~/tilde",
		"/Users/example/../escape",
		"/",
		"///",
		"/Users/example/bad\x00path",
		"/Users/example/bad\npath",
	} {
		if _, err := NewMacServiceProfile(badHome, "", nil); err == nil {
			t.Errorf("expected error for persona_home=%q", badHome)
		}
	}

	for _, badPath := range []string{
		":/usr/bin",
		"/usr/bin:",
		"/usr/bin::/bin",
		"relative/bin",
		"/usr/../bin",
		"/opt/bin\x00",
	} {
		if _, err := NewMacServiceProfile(validHome, badPath, nil); err == nil {
			t.Errorf("expected error for path=%q", badPath)
		}
	}

	_, legacyHomeKey := compat.EnvNames("PERSONA_HOME")
	for _, badEnv := range []map[string]string{
		{"": "val"},
		{"1BAD": "val"},
		{"BAD=KEY": "val"},
		{"PATH": "/evil"},
		{"HOME": "/evil"},
		{"IFS": " "},
		{"PERSONA_HOME": "/evil"},
		{legacyHomeKey: "/evil"},
		{"DYLD_INSERT_LIBRARIES": "/evil.dylib"},
		{"LD_PRELOAD": "/evil.so"},
		{"GOOD_KEY": "bad\x00val"},
		{"GOOD_KEY": "bad\nval"},
		{"GOOD_KEY": "bad\rval"},
	} {
		if _, err := NewMacServiceProfile(validHome, "", badEnv); err == nil {
			t.Errorf("expected error for env=%v", badEnv)
		}
	}

	profilePath := filepath.Join(t.TempDir(), "mac-service.json")
	for _, raw := range []string{`null`, `{}`, `{"persona_home":"relative"}`, `{not-json`} {
		if err := os.WriteFile(profilePath, []byte(raw), 0o600); err != nil {
			t.Fatal(err)
		}
		if _, err := LoadMacServiceProfile(profilePath); err == nil {
			t.Errorf("LoadMacServiceProfile(%s) unexpectedly succeeded", raw)
		}
	}
	if _, err := LoadMacServiceProfile(filepath.Join(t.TempDir(), "missing.json")); !errors.Is(err, os.ErrNotExist) {
		t.Fatalf("missing profile err = %v, want os.ErrNotExist", err)
	}
}

func TestMacServiceProfilePathRespectsXDGConfigHome(t *testing.T) {
	cleanMacServiceTestEnv(t)
	home := "/Users/example"
	if got := MacServiceProfilePath(home); got != filepath.Join(home, ".config", "persona", "mac-service.json") {
		t.Fatalf("default profile path = %q", got)
	}
	t.Setenv("XDG_CONFIG_HOME", "/Users/example/custom-xdg/")
	if got := MacServiceProfilePath(home); got != filepath.Join("/Users/example/custom-xdg", "persona", "mac-service.json") {
		t.Fatalf("XDG profile path = %q", got)
	}
	for _, badXDG := range []string{"relative/xdg", "/Users/example/../xdg", "/tmp/bad\nxdg"} {
		t.Setenv("XDG_CONFIG_HOME", badXDG)
		if got := MacServiceProfilePath(home); got != filepath.Join(home, ".config", "persona", "mac-service.json") {
			t.Fatalf("invalid XDG %q gave %q", badXDG, got)
		}
	}
}

func TestMacServiceDataDirPrecedence(t *testing.T) {
	home := t.TempDir()
	cleanMacServiceTestEnv(t)

	// 4. Default ~/.persona when nothing is configured.
	got, err := MacServiceDataDir(home)
	if err != nil || got != filepath.Join(home, ".persona") {
		t.Fatalf("default: got=%q err=%v", got, err)
	}

	// 3b. Legacy former-brand LaunchAgent plist.
	launchAgents := filepath.Join(home, "Library", "LaunchAgents")
	if err := os.MkdirAll(launchAgents, 0o755); err != nil {
		t.Fatal(err)
	}
	_, legacyHomeKey := compat.EnvNames("PERSONA_HOME")
	legacyPlist := `<?xml version="1.0" encoding="UTF-8"?>
<plist version="1.0"><dict>
  <key>Label</key><string>` + compat.NodeLabel + `</string>
  <key>EnvironmentVariables</key><dict>
    <key>` + legacyHomeKey + `</key><string>~/legacy-alt</string>
  </dict>
</dict></plist>`
	if err := os.WriteFile(filepath.Join(launchAgents, compat.NodeLabel+".plist"), []byte(legacyPlist), 0o644); err != nil {
		t.Fatal(err)
	}
	got, err = MacServiceDataDir(home)
	if err != nil || got != filepath.Join(home, "legacy-alt") {
		t.Fatalf("legacy compat plist: got=%q err=%v", got, err)
	}

	// 3a. com.persona.node.plist beats former-brand plist.
	personaPlist := `<?xml version="1.0" encoding="UTF-8"?>
<plist version="1.0"><dict>
  <key>Label</key><string>com.persona.node</string>
  <key>EnvironmentVariables</key><dict>
    <key>PERSONA_HOME</key><string>~/plist-profile</string>
  </dict>
</dict></plist>`
	if err := os.WriteFile(filepath.Join(launchAgents, "com.persona.node.plist"), []byte(personaPlist), 0o644); err != nil {
		t.Fatal(err)
	}
	got, err = MacServiceDataDir(home)
	if err != nil || got != filepath.Join(home, "plist-profile") {
		t.Fatalf("com.persona.node.plist: got=%q err=%v", got, err)
	}

	// 2. mac-service.json beats LaunchAgent plists.
	profileTarget := "/Users/example/.persona-service"
	profilePath := MacServiceProfilePath(home)
	prof, err := NewMacServiceProfile(profileTarget, "", nil)
	if err != nil {
		t.Fatal(err)
	}
	if err := WriteMacServiceProfile(profilePath, prof); err != nil {
		t.Fatal(err)
	}
	got, err = MacServiceDataDir(home)
	if err != nil || got != profileTarget {
		t.Fatalf("mac-service.json: got=%q want=%q err=%v", got, profileTarget, err)
	}

	// 1. Explicit PERSONA_HOME beats mac-service.json, and explicit empty selects default.
	t.Setenv("PERSONA_HOME", "~/env-override")
	got, err = MacServiceDataDir(home)
	if err != nil || got != filepath.Join(home, "env-override") {
		t.Fatalf("explicit env: got=%q err=%v", got, err)
	}
	t.Setenv("PERSONA_HOME", "")
	got, err = MacServiceDataDir(home)
	if err != nil || got != filepath.Join(home, ".persona") {
		t.Fatalf("explicit empty env: got=%q err=%v", got, err)
	}
}

func TestMacServiceDataDirFailsOnInvalidProfile(t *testing.T) {
	home := t.TempDir()
	cleanMacServiceTestEnv(t)
	profilePath := MacServiceProfilePath(home)
	if err := os.MkdirAll(filepath.Dir(profilePath), 0o700); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(profilePath, []byte(`{"persona_home":"relative"}`), 0o600); err != nil {
		t.Fatal(err)
	}
	if _, err := MacServiceDataDir(home); err == nil {
		t.Fatal("expected error when mac-service.json is invalid")
	}
}

func TestMergeMacServicePATHAndApplyProfile(t *testing.T) {
	home := "/Users/example"
	merged := MergeMacServicePATH("/opt/custom/bin:/usr/local/bin", "/usr/local/bin:/usr/bin:/bin", home)
	want := strings.Join([]string{
		"/opt/custom/bin",
		"/usr/local/bin",
		"/usr/bin",
		"/bin",
		"/opt/homebrew/bin",
		filepath.Join(home, ".local", "bin"),
	}, ":")
	if merged != want {
		t.Fatalf("MergeMacServicePATH = %q, want %q", merged, want)
	}

	if runtime.GOOS == "windows" {
		return
	}
	realHome := t.TempDir()
	cleanMacServiceTestEnv(t, "CUSTOM_VAR", "PRESET_VAR")
	t.Setenv("HOME", realHome)
	t.Setenv("PATH", "/usr/bin:/bin")
	t.Setenv("PRESET_VAR", "keep-me")

	target := filepath.Join(realHome, ".persona-custom")
	prof, err := NewMacServiceProfile(target, "/opt/homebrew/bin:/custom/bin", map[string]string{
		"CUSTOM_VAR": "from-profile",
		"PRESET_VAR": "do-not-overwrite",
	})
	if err != nil {
		t.Fatal(err)
	}
	if err := WriteMacServiceProfile(MacServiceProfilePath(realHome), prof); err != nil {
		t.Fatal(err)
	}

	gotHome, err := ApplyMacServiceProfile()
	if err != nil {
		t.Fatalf("ApplyMacServiceProfile: %v", err)
	}
	if gotHome != target {
		t.Fatalf("gotHome = %q, want %q", gotHome, target)
	}
	if Getenv("PERSONA_HOME") != target {
		t.Fatalf("PERSONA_HOME = %q, want %q", Getenv("PERSONA_HOME"), target)
	}
	if os.Getenv("CUSTOM_VAR") != "from-profile" {
		t.Fatalf("CUSTOM_VAR = %q", os.Getenv("CUSTOM_VAR"))
	}
	if os.Getenv("PRESET_VAR") != "keep-me" {
		t.Fatalf("PRESET_VAR = %q, expected process env to win", os.Getenv("PRESET_VAR"))
	}
	wantPATH := strings.Join([]string{
		"/opt/homebrew/bin",
		"/custom/bin",
		"/usr/bin",
		"/bin",
		"/usr/local/bin",
		filepath.Join(realHome, ".local", "bin"),
	}, ":")
	if os.Getenv("PATH") != wantPATH {
		t.Fatalf("PATH = %q, want %q", os.Getenv("PATH"), wantPATH)
	}
}
