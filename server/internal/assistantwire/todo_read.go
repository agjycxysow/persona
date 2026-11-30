package assistantwire

import (
	"time"

	"github.com/nwverse/persona/server/internal/wireids"
)

type TodoLifecycleCode string
type TodoExecutionCode string
type TodoCloseReasonCode string
type TodoDisplaySection string

// TodoDisplayState is the adapter's presentation of the stored lifecycle and execution states.
type TodoDisplayState struct {
	Section        TodoDisplaySection
	Lifecycle      TodoLifecycleCode
	ExecutionState TodoExecutionCode
	CloseReason    TodoCloseReasonCode
	AskID          TodoAskID
	WaitSource     string
	WaitReference  string
	WakeAt         time.Time
}

// TodoRepositoryID identifies a bound repository. Unbound pull requests use their canonical host and repository path.
type TodoRepositoryID string

// TodoAskID identifies the outstanding question of a specific to-do round.
type TodoAskID string

// TodoWaitTargetKind is the identity carried by a primary wait.
type TodoWaitTargetKind string

const (
	TodoWaitTargetPullRequest TodoWaitTargetKind = "pull_request"
	TodoWaitTargetTodo        TodoWaitTargetKind = "todo"
	TodoWaitTargetBlocker     TodoWaitTargetKind = "blocker"
	TodoWaitTargetExternal    TodoWaitTargetKind = "external_target"
)

// TodoPrimaryWait carries the display and the exact identity of the wait selected by the manager.
// RepoKey and PRNumber identify a pull request across managers and independent of repository bindings.
type TodoPrimaryWait struct {
	TodoWait
	TargetKind TodoWaitTargetKind `json:"target_kind"`
	RepoID     TodoRepositoryID   `json:"repo_id,omitempty"`
	RepoKey    string             `json:"repo_key,omitempty"`
	PRNumber   int                `json:"pr_number,omitempty"`
	TodoID     wireids.TodoID     `json:"todo_id,omitempty"`
	BlockerID  TodoBlockerID      `json:"blocker_id,omitempty"`
}

// TodoReadCapabilities describes the server contract independently of the selected board layout.
type TodoReadCapabilities struct {
	Version          int  `json:"version"`
	CanonicalStates  bool `json:"canonical_states"`
	ProjectGroups    bool `json:"project_groups"`
	PrimaryWait      bool `json:"primary_wait"`
	PendingDecisions bool `json:"pending_decisions"`
	WriteCounts      bool `json:"write_counts"`
}

// TodoReadMetadata is the optional contract and settings snapshot on list and settings responses.
type TodoReadMetadata struct {
	SettingsRevision string                `json:"settings_revision,omitempty"`
	TodoContract     *TodoReadCapabilities `json:"todo_contract,omitempty"`
}
