package db

import (
	"fmt"
	"os"
	"strconv"
	"strings"
	"time"
)

// EnvSessionTimeouts disables all per-pool Postgres session timeouts when set to "0", "false", or "off" (#18578 PR-3).
const EnvSessionTimeouts = "PERSONA_DB_SESSION_TIMEOUTS"

// PoolSessionTimeouts configures Postgres session-level idle_in_transaction_session_timeout and lock_timeout.
type PoolSessionTimeouts struct {
	IdleInTx    time.Duration
	LockTimeout time.Duration
}

// defaultPoolSessionTimeouts returns conservative per-role PG timeouts that terminate leaked
// transactions and runaway lock waits without false-killing normal manager/hub traffic (#18578).
func defaultPoolSessionTimeouts(role PoolRole) PoolSessionTimeouts {
	switch role {
	case PoolForeground:
		return PoolSessionTimeouts{IdleInTx: 30 * time.Second, LockTimeout: 15 * time.Second}
	case PoolBackground:
		return PoolSessionTimeouts{IdleInTx: 60 * time.Second, LockTimeout: 30 * time.Second}
	case PoolControl:
		return PoolSessionTimeouts{IdleInTx: 10 * time.Second, LockTimeout: 5 * time.Second}
	default:
		// PoolPrimary (hub or single-pool callers).
		return PoolSessionTimeouts{IdleInTx: 60 * time.Second, LockTimeout: 30 * time.Second}
	}
}

func sessionTimeoutsEnvDisabled() bool {
	switch strings.ToLower(strings.TrimSpace(os.Getenv(EnvSessionTimeouts))) {
	case "0", "false", "off", "no":
		return true
	default:
		return false
	}
}

func parsePGTimeoutEnv(key string) (time.Duration, bool) {
	raw := strings.TrimSpace(os.Getenv(key))
	if raw == "" {
		return 0, false
	}
	if strings.EqualFold(raw, "off") || raw == "0" {
		return 0, true
	}
	if ms, err := strconv.ParseInt(raw, 10, 64); err == nil && ms >= 0 {
		return time.Duration(ms) * time.Millisecond, true
	}
	if d, err := time.ParseDuration(raw); err == nil && d >= 0 {
		return d, true
	}
	return 0, false
}

func resolvePoolSessionTimeouts(role PoolRole, cfg *openConfig) PoolSessionTimeouts {
	if cfg != nil && cfg.sessionTimeoutsOff {
		return PoolSessionTimeouts{}
	}
	if sessionTimeoutsEnvDisabled() {
		return PoolSessionTimeouts{}
	}
	if cfg != nil && cfg.sessionTimeoutsSet {
		return cfg.sessionTimeouts
	}
	out := defaultPoolSessionTimeouts(role)
	if d, ok := parsePGTimeoutEnv("PERSONA_DB_IDLE_IN_TX_TIMEOUT"); ok {
		out.IdleInTx = d
	}
	if d, ok := parsePGTimeoutEnv("PERSONA_DB_LOCK_TIMEOUT"); ok {
		out.LockTimeout = d
	}
	if role.name != "" {
		suffix := "_" + strings.ToUpper(role.name)
		if d, ok := parsePGTimeoutEnv("PERSONA_DB_IDLE_IN_TX_TIMEOUT" + suffix); ok {
			out.IdleInTx = d
		}
		if d, ok := parsePGTimeoutEnv("PERSONA_DB_LOCK_TIMEOUT" + suffix); ok {
			out.LockTimeout = d
		}
	}
	return out
}

func applySessionTimeouts(params map[string]string, role PoolRole, cfg *openConfig) {
	if params == nil {
		return
	}
	t := resolvePoolSessionTimeouts(role, cfg)
	explicit := cfg != nil && (cfg.sessionTimeoutsSet || cfg.sessionTimeoutsOff)
	if t.IdleInTx > 0 {
		if _, exists := params["idle_in_transaction_session_timeout"]; !exists || explicit {
			params["idle_in_transaction_session_timeout"] = fmt.Sprintf("%d", max(int64(1), t.IdleInTx.Milliseconds()))
		}
	} else if explicit {
		delete(params, "idle_in_transaction_session_timeout")
	}
	if t.LockTimeout > 0 {
		if _, exists := params["lock_timeout"]; !exists || explicit {
			params["lock_timeout"] = fmt.Sprintf("%d", max(int64(1), t.LockTimeout.Milliseconds()))
		}
	} else if explicit {
		delete(params, "lock_timeout")
	}
}

// WithSessionTimeouts overrides Postgres idle_in_transaction_session_timeout and lock_timeout for
// all pools opened by this DB (0 disables the respective timeout).
func WithSessionTimeouts(idleInTx, lockTimeout time.Duration) OpenOption {
	return func(c *openConfig) {
		c.sessionTimeoutsSet = true
		c.sessionTimeoutsOff = false
		c.sessionTimeouts = PoolSessionTimeouts{IdleInTx: idleInTx, LockTimeout: lockTimeout}
	}
}

// WithSessionTimeoutsOff disables per-pool Postgres session timeouts on this DB.
func WithSessionTimeoutsOff() OpenOption {
	return func(c *openConfig) {
		c.sessionTimeoutsOff = true
	}
}
