package identity

import (
	"bytes"
	"encoding/json"
	"encoding/xml"
	"errors"
	"fmt"
	"io"
	"maps"
	"os"
	"path"
	"path/filepath"
	"slices"
	"strings"
	"unicode"

	"github.com/nwverse/persona/server/internal/compat"
)

const (
	macServiceProfileFileName = "mac-service.json"
	maxMacServiceProfileBytes = 64 << 10
)

var macServiceDefaultPATHDirs = []string{
	"/opt/homebrew/bin",
	"/usr/local/bin",
}

// MacServiceProfile holds the user-mutable macOS LaunchAgent runtime overrides stored outside the sealed app bundle
// (~/.config/persona/mac-service.json). Fields are unexported so invalid paths or unsafe environment keys cannot be
// constructed directly.
type MacServiceProfile struct {
	personaHome string
	path        string
	env         map[string]string
}

type macServiceProfileWire struct {
	PersonaHome string            `json:"persona_home"`
	Path        string            `json:"path,omitempty"`
	Env         map[string]string `json:"env,omitempty"`
}

// NewMacServiceProfile validates and constructs a MacServiceProfile.
func NewMacServiceProfile(personaHome, pathValue string, env map[string]string) (MacServiceProfile, error) {
	normHome, err := validateMacServicePersonaHome(personaHome)
	if err != nil {
		return MacServiceProfile{}, err
	}
	normPath, err := validateMacServicePATH(pathValue)
	if err != nil {
		return MacServiceProfile{}, err
	}
	normEnv, err := validateMacServiceEnv(env)
	if err != nil {
		return MacServiceProfile{}, err
	}
	return MacServiceProfile{
		personaHome: normHome,
		path:        normPath,
		env:         normEnv,
	}, nil
}

// PersonaHome returns the configured PERSONA_HOME directory.
func (p MacServiceProfile) PersonaHome() string { return p.personaHome }

// Path returns the configured PATH prefix string, or "" when unset.
func (p MacServiceProfile) Path() string { return p.path }

// Env returns a defensive copy of the custom environment variables, or nil when empty.
func (p MacServiceProfile) Env() map[string]string {
	if len(p.env) == 0 {
		return nil
	}
	return maps.Clone(p.env)
}

// IsZero reports whether p is the zero MacServiceProfile.
func (p MacServiceProfile) IsZero() bool {
	return p.personaHome == "" && p.path == "" && len(p.env) == 0
}

// Validate checks that p holds a valid macOS service profile.
func (p MacServiceProfile) Validate() error {
	_, err := NewMacServiceProfile(p.personaHome, p.path, p.env)
	return err
}

// MarshalJSON encodes p after validating all fields.
func (p MacServiceProfile) MarshalJSON() ([]byte, error) {
	norm, err := NewMacServiceProfile(p.personaHome, p.path, p.env)
	if err != nil {
		return nil, err
	}
	return json.Marshal(macServiceProfileWire{
		PersonaHome: norm.personaHome,
		Path:        norm.path,
		Env:         norm.env,
	})
}

// UnmarshalJSON decodes and strictly validates a macOS service profile JSON object.
func (p *MacServiceProfile) UnmarshalJSON(data []byte) error {
	if bytes.Equal(bytes.TrimSpace(data), []byte("null")) {
		return errors.New("mac-service profile must be a JSON object")
	}
	var wire macServiceProfileWire
	if err := json.Unmarshal(data, &wire); err != nil {
		return err
	}
	parsed, err := NewMacServiceProfile(wire.PersonaHome, wire.Path, wire.Env)
	if err != nil {
		return err
	}
	*p = parsed
	return nil
}

func hasControlRune(s string) bool {
	for _, r := range s {
		if r < 0x20 || r == 0x7f {
			return true
		}
	}
	return false
}

func hasDotDotSegment(p string) bool {
	return slices.Contains(strings.Split(p, "/"), "..")
}

func validateMacServicePersonaHome(raw string) (string, error) {
	if strings.TrimSpace(raw) == "" {
		return "", errors.New("mac-service persona_home is required")
	}
	if hasControlRune(raw) {
		return "", errors.New("mac-service persona_home contains control characters")
	}
	if !strings.HasPrefix(raw, "/") {
		return "", fmt.Errorf("mac-service persona_home %q must be an absolute path", raw)
	}
	if hasDotDotSegment(raw) {
		return "", fmt.Errorf("mac-service persona_home %q must not contain '..' segments", raw)
	}
	cleaned := path.Clean(raw)
	if cleaned == "/" {
		return "", errors.New("mac-service persona_home must not be '/'")
	}
	return cleaned, nil
}

func validateMacServicePATH(raw string) (string, error) {
	if raw == "" {
		return "", nil
	}
	if hasControlRune(raw) {
		return "", errors.New("mac-service path contains control characters")
	}
	parts := strings.Split(raw, ":")
	cleaned := make([]string, 0, len(parts))
	for _, entry := range parts {
		if entry == "" || strings.TrimSpace(entry) == "" {
			return "", errors.New("mac-service path must not contain empty entries")
		}
		if !strings.HasPrefix(entry, "/") {
			return "", fmt.Errorf("mac-service path entry %q must be an absolute path", entry)
		}
		if hasDotDotSegment(entry) {
			return "", fmt.Errorf("mac-service path entry %q must not contain '..' segments", entry)
		}
		cleaned = append(cleaned, path.Clean(entry))
	}
	return strings.Join(cleaned, ":"), nil
}

func isPOSIXEnvKey(key string) bool {
	if key == "" {
		return false
	}
	for i := 0; i < len(key); i++ {
		c := key[i]
		isLetterOrUnderscore := (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || c == '_'
		isDigit := c >= '0' && c <= '9'
		if i == 0 && !isLetterOrUnderscore {
			return false
		}
		if i > 0 && !isLetterOrUnderscore && !isDigit {
			return false
		}
	}
	return true
}

func isUnsafeMacServiceEnvKey(key string) bool {
	currentHome, legacyHome := compat.EnvNames("PERSONA_HOME")
	switch key {
	case "PATH", "HOME", "IFS", currentHome, legacyHome:
		return true
	}
	return strings.HasPrefix(key, "DYLD_") || strings.HasPrefix(key, "LD_")
}

func validateMacServiceEnv(env map[string]string) (map[string]string, error) {
	if len(env) == 0 {
		return nil, nil
	}
	out := make(map[string]string, len(env))
	for k, v := range env {
		if !isPOSIXEnvKey(k) {
			return nil, fmt.Errorf("mac-service env key %q is not a valid environment variable name", k)
		}
		if isUnsafeMacServiceEnvKey(k) {
			return nil, fmt.Errorf("mac-service env key %q is not allowed", k)
		}
		if strings.ContainsAny(v, "\x00\r\n") {
			return nil, fmt.Errorf("mac-service env value for %q contains invalid control characters", k)
		}
		out[k] = v
	}
	return out, nil
}

// MacServiceProfilePath returns the path to ~/.config/persona/mac-service.json (respecting XDG_CONFIG_HOME when it
// names a clean absolute POSIX directory).
func MacServiceProfilePath(home string) string {
	return macServiceProfilePath(home, os.Getenv)
}

func macServiceProfilePath(home string, getenv func(string) string) string {
	if getenv != nil {
		if xdg := getenv("XDG_CONFIG_HOME"); xdg != "" && !hasControlRune(xdg) && strings.HasPrefix(xdg, "/") && !hasDotDotSegment(xdg) {
			return filepath.Join(filepath.Clean(xdg), "persona", macServiceProfileFileName)
		}
	}
	if home == "" {
		return ""
	}
	return filepath.Join(home, ".config", "persona", macServiceProfileFileName)
}

// LoadMacServiceProfile reads and strictly validates the profile at profilePath.
func LoadMacServiceProfile(profilePath string) (MacServiceProfile, error) {
	if strings.TrimSpace(profilePath) == "" {
		return MacServiceProfile{}, errors.New("mac-service profile path is empty")
	}
	f, err := os.Open(profilePath)
	if err != nil {
		return MacServiceProfile{}, err
	}
	defer f.Close()

	data, err := io.ReadAll(io.LimitReader(f, maxMacServiceProfileBytes+1))
	if err != nil {
		return MacServiceProfile{}, err
	}
	if len(data) > maxMacServiceProfileBytes {
		return MacServiceProfile{}, fmt.Errorf("mac-service profile %s exceeds %d bytes", profilePath, maxMacServiceProfileBytes)
	}
	var p MacServiceProfile
	if err := json.Unmarshal(data, &p); err != nil {
		return MacServiceProfile{}, fmt.Errorf("invalid mac-service profile %s: %w", profilePath, err)
	}
	if err := p.Validate(); err != nil {
		return MacServiceProfile{}, fmt.Errorf("invalid mac-service profile %s: %w", profilePath, err)
	}
	return p, nil
}

// WriteMacServiceProfile validates profile and atomically writes it to profilePath with mode 0600.
func WriteMacServiceProfile(profilePath string, profile MacServiceProfile) error {
	if strings.TrimSpace(profilePath) == "" {
		return errors.New("mac-service profile path is empty")
	}
	norm, err := NewMacServiceProfile(profile.personaHome, profile.path, profile.env)
	if err != nil {
		return err
	}
	encoded, err := json.MarshalIndent(macServiceProfileWire{
		PersonaHome: norm.personaHome,
		Path:        norm.path,
		Env:         norm.env,
	}, "", "  ")
	if err != nil {
		return err
	}
	encoded = append(encoded, '\n')

	dir := filepath.Dir(profilePath)
	if err := os.MkdirAll(dir, 0o700); err != nil {
		return err
	}
	f, err := os.CreateTemp(dir, "."+macServiceProfileFileName+".tmp-*")
	if err != nil {
		return err
	}
	tmp := f.Name()
	cleanup := func(cause error) error {
		_ = f.Close()
		_ = os.Remove(tmp)
		return cause
	}
	if err := f.Chmod(0o600); err != nil {
		return cleanup(err)
	}
	if _, err := f.Write(encoded); err != nil {
		return cleanup(err)
	}
	if err := f.Sync(); err != nil {
		return cleanup(err)
	}
	if err := f.Close(); err != nil {
		_ = os.Remove(tmp)
		return err
	}
	if err := os.Rename(tmp, profilePath); err != nil {
		_ = os.Remove(tmp)
		return err
	}
	return nil
}

// MergeMacServicePATH merges profilePath entries, currentPath entries, and standard macOS tool directories
// (/opt/homebrew/bin, /usr/local/bin, ~/.local/bin) while preserving order and removing duplicates.
func MergeMacServicePATH(profilePath, currentPath, home string) string {
	var candidates []string
	appendSplit := func(raw string) {
		for _, part := range strings.Split(raw, ":") {
			if part != "" {
				candidates = append(candidates, part)
			}
		}
	}
	appendSplit(profilePath)
	appendSplit(currentPath)
	candidates = append(candidates, macServiceDefaultPATHDirs...)
	if home != "" {
		candidates = append(candidates, filepath.Join(home, ".local", "bin"))
	}

	seen := make(map[string]bool, len(candidates))
	merged := make([]string, 0, len(candidates))
	for _, entry := range candidates {
		cleaned := filepath.Clean(entry)
		if cleaned == "" || seen[cleaned] {
			continue
		}
		seen[cleaned] = true
		merged = append(merged, cleaned)
	}
	return strings.Join(merged, ":")
}

// ApplyMacServiceProfile resolves PERSONA_HOME for --mac-service, loads ~/.config/persona/mac-service.json (when
// present), and applies PERSONA_HOME, merged PATH, and custom env variables to the current process.
func ApplyMacServiceProfile() (string, error) {
	home, _ := os.UserHomeDir()
	return applyMacServiceProfile(home, os.LookupEnv, os.Setenv, Setenv)
}

func applyMacServiceProfile(
	home string,
	lookupEnv func(string) (string, bool),
	setenv func(string, string) error,
	setCompatEnv func(string, string) error,
) (string, error) {
	getenv := func(key string) string {
		if lookupEnv == nil {
			return ""
		}
		v, _ := lookupEnv(key)
		return v
	}

	profilePath := macServiceProfilePath(home, getenv)
	var (
		profile    MacServiceProfile
		hasProfile bool
	)
	if profilePath != "" {
		loaded, err := LoadMacServiceProfile(profilePath)
		switch {
		case err == nil:
			profile = loaded
			hasProfile = true
		case !errors.Is(err, os.ErrNotExist):
			return "", err
		}
	}

	personaHome := ""
	if explicit, ok := lookupCompatEnv(lookupEnv, "PERSONA_HOME"); ok {
		if explicit != "" {
			personaHome = normalizeExplicitRoot(home, explicit)
		} else {
			personaHome = defaultDataDir(home)
		}
	} else if hasProfile {
		personaHome = profile.PersonaHome()
	} else if legacy := legacyMacNodePersonaHome(home); legacy != "" {
		personaHome = legacy
	} else {
		personaHome = defaultDataDir(home)
	}

	if err := setCompatEnv("PERSONA_HOME", personaHome); err != nil {
		return "", err
	}

	mergedPATH := MergeMacServicePATH(profile.Path(), getenv("PATH"), home)
	if mergedPATH != "" {
		if err := setenv("PATH", mergedPATH); err != nil {
			return "", err
		}
	}

	if hasProfile && len(profile.env) > 0 {
		keys := make([]string, 0, len(profile.env))
		for k := range profile.env {
			keys = append(keys, k)
		}
		slices.Sort(keys)
		for _, k := range keys {
			v := profile.env[k]
			if _, ok := lookupCompatEnv(lookupEnv, k); ok {
				continue
			}
			cur, leg := compat.EnvNames(k)
			if cur != k || leg != k {
				if err := setCompatEnv(k, v); err != nil {
					return "", err
				}
				continue
			}
			if err := setenv(k, v); err != nil {
				return "", err
			}
		}
	}

	return personaHome, nil
}

func lookupCompatEnv(lookupEnv func(string) (string, bool), name string) (string, bool) {
	if lookupEnv == nil {
		return "", false
	}
	current, legacy := compat.EnvNames(name)
	if v, ok := lookupEnv(current); ok {
		return v, true
	}
	if legacy != current {
		if v, ok := lookupEnv(legacy); ok {
			return v, true
		}
	}
	return "", false
}

func legacyMacNodePersonaHome(home string) string {
	if home == "" {
		return ""
	}
	currentHomeKey, legacyHomeKey := compat.EnvNames("PERSONA_HOME")
	names := []string{"com.persona.node.plist", compat.NodeLabel + ".plist"}
	for _, name := range names {
		plistPath := filepath.Join(home, "Library", "LaunchAgents", name)
		data, err := os.ReadFile(plistPath)
		if err != nil || bytes.HasPrefix(data, []byte("bplist")) {
			continue
		}
		envVars := parsePlistEnvironmentVariables(data)
		if len(envVars) == 0 {
			continue
		}
		raw := envVars[currentHomeKey]
		if raw == "" {
			raw = envVars[legacyHomeKey]
		}
		if normalized := normalizeLegacyPlistPersonaHome(home, raw); normalized != "" {
			return normalized
		}
	}
	return ""
}

func normalizeLegacyPlistPersonaHome(home, raw string) string {
	if strings.TrimSpace(raw) == "" || hasControlRune(raw) || strings.ContainsFunc(raw, unicode.IsControl) {
		return ""
	}
	if hasDotDotSegment(raw) {
		return ""
	}
	resolved := normalizeExplicitRoot(home, raw)
	if resolved == "" || resolved == "/" || resolved == "." {
		return ""
	}
	return resolved
}

func parsePlistEnvironmentVariables(data []byte) map[string]string {
	d := xml.NewDecoder(bytes.NewReader(data))
	if err := enterXMLElement(d, "plist"); err != nil {
		return nil
	}
	if err := enterXMLElement(d, "dict"); err != nil {
		return nil
	}
	var key string
	haveKey := false
	for {
		tok, err := d.Token()
		if err != nil {
			return nil
		}
		switch t := tok.(type) {
		case xml.StartElement:
			if t.Name.Local == "key" {
				if err := d.DecodeElement(&key, &t); err != nil {
					return nil
				}
				haveKey = true
				continue
			}
			if !haveKey {
				return nil
			}
			if key == "EnvironmentVariables" && t.Name.Local == "dict" {
				return decodePlistStringDict(d)
			}
			if err := d.Skip(); err != nil {
				return nil
			}
			key, haveKey = "", false
		case xml.EndElement:
			return nil
		}
	}
}

func enterXMLElement(d *xml.Decoder, name string) error {
	for {
		tok, err := d.Token()
		if err != nil {
			return err
		}
		switch t := tok.(type) {
		case xml.StartElement:
			if t.Name.Local != name {
				return fmt.Errorf("unexpected <%s>, want <%s>", t.Name.Local, name)
			}
			return nil
		case xml.EndElement:
			return fmt.Errorf("unexpected </%s>, want <%s>", t.Name.Local, name)
		}
	}
}

func decodePlistStringDict(d *xml.Decoder) map[string]string {
	out := map[string]string{}
	var key string
	haveKey := false
	for {
		tok, err := d.Token()
		if err != nil {
			return out
		}
		switch t := tok.(type) {
		case xml.StartElement:
			if t.Name.Local == "key" {
				if err := d.DecodeElement(&key, &t); err != nil {
					return out
				}
				haveKey = true
				continue
			}
			if !haveKey {
				return out
			}
			if t.Name.Local == "string" {
				var val string
				if err := d.DecodeElement(&val, &t); err != nil {
					return out
				}
				out[key] = val
			} else if err := d.Skip(); err != nil {
				return out
			}
			key, haveKey = "", false
		case xml.EndElement:
			if t.Name.Local == "dict" {
				return out
			}
		}
	}
}
