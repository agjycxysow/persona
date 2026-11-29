package extwire

import (
	"errors"
	"net"
	"net/url"
	"strconv"
	"strings"
	"unicode"

	"github.com/nwverse/persona/sdk/go/wire"
)

const (
	// LoopbackCallbackPrefix is the hub path prefix for one-time same-machine Web loopback OAuth callbacks.
	LoopbackCallbackPrefix = "/api/v1/auth/extension-loopback/"
	// LoopbackCallbackPattern is the ServeMux pattern registered on the hub for loopback OAuth callbacks.
	LoopbackCallbackPattern = "GET /api/v1/auth/extension-loopback/{token}"
)

// LoopbackAuthOutcome is the closed status of a hub-managed loopback OAuth callback or poll.
type LoopbackAuthOutcome string

const (
	LoopbackOutcomePending          LoopbackAuthOutcome = "pending"
	LoopbackOutcomeCompleted        LoopbackAuthOutcome = "completed"
	LoopbackOutcomeNextStep         LoopbackAuthOutcome = "next_step"
	LoopbackOutcomeOAuthError       LoopbackAuthOutcome = "oauth_error"
	LoopbackOutcomeStateMismatch    LoopbackAuthOutcome = "state_mismatch"
	LoopbackOutcomeInvalidOrExpired LoopbackAuthOutcome = "invalid_or_expired"
	LoopbackOutcomeFailed           LoopbackAuthOutcome = "failed"
)

// Valid reports whether o is a known LoopbackAuthOutcome.
func (o LoopbackAuthOutcome) Valid() bool {
	switch o {
	case LoopbackOutcomePending, LoopbackOutcomeCompleted, LoopbackOutcomeNextStep,
		LoopbackOutcomeOAuthError, LoopbackOutcomeStateMismatch,
		LoopbackOutcomeInvalidOrExpired, LoopbackOutcomeFailed:
		return true
	}
	return false
}

// LoopbackAuthCallbackParams is HubExtensionAuthLoopbackCallback's params: the browser's OAuth redirect to the hub.
type LoopbackAuthCallbackParams struct {
	Token       string               `json:"token"`
	Code        string               `json:"code,omitempty"`
	State       wire.AuthPromptState `json:"state,omitempty"`
	ErrorReason string               `json:"error_reason,omitempty"`
}

// LoopbackAuthCallbackResult is HubExtensionAuthLoopbackCallback's answer.
type LoopbackAuthCallbackResult struct {
	Outcome LoopbackAuthOutcome `json:"outcome"`
}

const maxLoopbackCallbackURLLen = 2048

// ValidateLoopbackCallbackURL strictly validates an optional callback_url passed to auth.step.
// Empty raw is valid (no loopback callback). Non-empty raw must be an explicit-port loopback HTTP URL
// (http://127.0.0.1:<port>/..., http://localhost:<port>/..., or http://[::1]:<port>/...) with no userInfo,
// @, \, control characters, whitespace, or fragment.
func ValidateLoopbackCallbackURL(raw string) error {
	if raw == "" {
		return nil
	}
	if len(raw) > maxLoopbackCallbackURLLen {
		return errors.New("callback_url too long")
	}
	if hasControlSpaceOrBackslash(raw) {
		return errors.New("callback_url contains forbidden characters")
	}
	if strings.ContainsRune(raw, '#') {
		return errors.New("callback_url must not contain a fragment")
	}
	if len(raw) < len("http://") || !strings.EqualFold(raw[:len("http://")], "http://") {
		return errors.New("callback_url must use http scheme")
	}
	rest := raw[len("http://"):]
	authEnd := strings.IndexAny(rest, "/?#")
	if authEnd <= 0 {
		return errors.New("callback_url must include an authority and path")
	}
	authority := rest[:authEnd]
	if strings.ContainsRune(authority, '@') {
		return errors.New("callback_url must not contain userInfo")
	}
	if rest[authEnd] != '/' {
		return errors.New("callback_url must include a path starting with /")
	}
	u, err := url.Parse(raw)
	if err != nil {
		return errors.New("callback_url is not a valid URL")
	}
	if !strings.EqualFold(u.Scheme, "http") || u.User != nil || u.Opaque != "" || u.Fragment != "" || u.RawFragment != "" {
		return errors.New("callback_url must be a plain loopback http URL")
	}
	if !strings.HasPrefix(u.Path, "/") {
		return errors.New("callback_url must include a path starting with /")
	}
	if _, ok := parseLoopbackAuthority(u.Host, true); !ok {
		return errors.New("callback_url host must be 127.0.0.1, localhost, or [::1] with an explicit port")
	}
	return nil
}

// LoopbackOriginFromHost validates a request Host header as a loopback authority (127.0.0.1, localhost, or [::1])
// and returns its canonical http://<host>:<port> origin (defaulting to :80 when the port is omitted).
func LoopbackOriginFromHost(host string) (string, bool) {
	if host == "" || hasControlSpaceOrBackslash(host) || strings.ContainsAny(host, "@/?#") {
		return "", false
	}
	norm, ok := parseLoopbackAuthority(host, false)
	if !ok {
		return "", false
	}
	return "http://" + norm, true
}

// IsSafeAuthWebURL reports whether raw is a credential-free https or loopback http URL with an explicit authority and host.
func IsSafeAuthWebURL(raw string) bool {
	if raw == "" || len(raw) > 4096 || hasControlSpaceOrBackslash(raw) {
		return false
	}
	var schemeLen int
	switch {
	case len(raw) >= 8 && strings.EqualFold(raw[:8], "https://"):
		schemeLen = 8
	case len(raw) >= 7 && strings.EqualFold(raw[:7], "http://"):
		schemeLen = 7
	default:
		return false
	}
	rest := raw[schemeLen:]
	authEnd := strings.IndexAny(rest, "/?#")
	authority := rest
	if authEnd >= 0 {
		authority = rest[:authEnd]
	}
	if authority == "" || strings.ContainsRune(authority, '@') {
		return false
	}
	u, err := url.Parse(raw)
	if err != nil || u.User != nil || u.Opaque != "" || u.Host == "" {
		return false
	}
	hostname := strings.ToLower(u.Hostname())
	if hostname == "" {
		return false
	}
	if strings.EqualFold(u.Scheme, "https") {
		return true
	}
	return strings.EqualFold(u.Scheme, "http") && (hostname == "127.0.0.1" || hostname == "localhost" || hostname == "::1")
}

// ValidLoopbackToken checks the syntactic bounds of a one-time base64url loopback callback token.
func ValidLoopbackToken(token string) bool {
	if len(token) < 32 || len(token) > 128 {
		return false
	}
	for i := 0; i < len(token); i++ {
		c := token[i]
		ok := (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '-' || c == '_'
		if !ok {
			return false
		}
	}
	return true
}

func hasControlSpaceOrBackslash(s string) bool {
	for _, r := range s {
		if r <= 0x20 || r == 0x7f || r == '\\' || unicode.IsSpace(r) {
			return true
		}
	}
	return false
}

func parseLoopbackAuthority(authority string, requirePort bool) (string, bool) {
	lower := strings.ToLower(authority)
	host, portStr, err := net.SplitHostPort(lower)
	if err != nil {
		if requirePort {
			return "", false
		}
		switch lower {
		case "127.0.0.1", "localhost", "[::1]":
			return lower + ":80", true
		default:
			return "", false
		}
	}
	port, err := strconv.Atoi(portStr)
	if err != nil || port < 1 || port > 65535 || strconv.Itoa(port) != portStr {
		return "", false
	}
	switch host {
	case "127.0.0.1", "localhost":
		if strings.HasPrefix(lower, "[") {
			return "", false
		}
		return host + ":" + portStr, true
	case "::1":
		if !strings.HasPrefix(lower, "[::1]:") {
			return "", false
		}
		return "[::1]:" + portStr, true
	default:
		return "", false
	}
}
