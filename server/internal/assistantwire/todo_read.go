package assistantwire

import (
	"time"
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
