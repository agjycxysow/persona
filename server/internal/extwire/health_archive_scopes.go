package extwire

// ScopeHealthArchiveRead: reading the Apple Health samples backed up to the hub (docs/assistant/health-archive.md).
// Granted by name only: never part of a token of every scope, and agents.read or assistant.ask do not include it.
// It opens the archive's read routes and nothing else; uploading and switching it stay with full credentials.
const ScopeHealthArchiveRead = "health.archive.read"

func init() {
	addRouteScopes(map[string]string{
		"GET /api/v1/assistant/health/archive/batches/{id}": ScopeHealthArchiveRead,
		"GET /api/v1/assistant/health/archive/changes":      ScopeHealthArchiveRead,
		"GET /api/v1/assistant/health/archive/samples":      ScopeHealthArchiveRead,
		"GET /api/v1/assistant/health/archive/status":       ScopeHealthArchiveRead,
		"GET /api/v1/assistant/health/archive/settings":     ScopeHealthArchiveRead,
	})
}
