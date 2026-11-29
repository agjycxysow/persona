package proto

// LegacyChannelBinding is a binding of a managed channel as clients and channels saved before endpoints and model
// policies (docs/protocol/rolling-upgrade-compatibility.md) send and keep it: one runtime or direct API under a
// launcher alias. The hub reads only its alias name, its Base URL and its defaults (assistant.legacyAliasesOf); no
// combination is judged by it.
type LegacyChannelBinding struct {
	// Runtime is the runtime; empty for a direct API.
	Runtime string `json:"runtime"`
	// Alias is the launcher name of this runtime on the channel.
	Alias string `json:"alias"`
	// API is the direct API protocol ("messages", "responses", "chat"); empty for a runtime.
	API string `json:"api,omitempty"`
	// BaseURL overrides the channel's Base URL for this runtime's protocol.
	BaseURL string `json:"base_url,omitempty"`
	// Model is the alias's default model.
	Model string `json:"model,omitempty"`
	// Effort is the alias's default effort.
	Effort string `json:"effort,omitempty"`
}
