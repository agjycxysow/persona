package proto

// AgentPreferenceEventType identifies which preferences a client should reload.
type AgentPreferenceEventType string

const (
	PinsEventType                 AgentPreferenceEventType = "pins"
	MutesEventType                AgentPreferenceEventType = "mutes"
	PersonaSessionFilterEventType AgentPreferenceEventType = "persona_session_filter"
)

// AgentPreferenceEvent tells clients to reload the changed preferences.
type AgentPreferenceEvent struct {
	Type AgentPreferenceEventType `json:"type"`
}
