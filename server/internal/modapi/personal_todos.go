package modapi

import (
	"context"
	"errors"
	"time"

	"github.com/nwverse/persona/server/internal/assistantwire"
	"github.com/nwverse/persona/server/internal/wireids"
)

const (
	PersonalTodosPath = assistantwire.PersonalTodosPath
	TodoRemindersJob  = "todo-reminders"
)

// PersonalTodoPort lets the personal checklist use the canonical to-do ledger and its reminder and import workers.
type PersonalTodoPort interface {
	List(ctx context.Context) ([]PersonalTodo, error)
	Get(ctx context.Context, id PersonalTodoID) (PersonalTodo, error)
	Create(ctx context.Context, title, notes string, plan PersonalTodoPlan) (PersonalTodo, error)
	Edit(ctx context.Context, id PersonalTodoID, edit PersonalTodoEdit) (PersonalTodo, error)
	Delegate(ctx context.Context, id PersonalTodoID) (PersonalTodoDelegation, error)
	Delete(ctx context.Context, id PersonalTodoID) error
	Someday(ctx context.Context, id PersonalTodoID, until PersonalTodoTime) (PersonalTodo, error)
	ClearSomeday(ctx context.Context, id PersonalTodoID) (PersonalTodo, error)
	Restore(ctx context.Context, id PersonalTodoID) (PersonalTodo, error)
	ImportReminders(ctx context.Context, items []ImportedReminder) (ReminderImportResult, error)
	Location(ctx context.Context) *time.Location
	RunReminders(ctx context.Context) error
}

// PersonalTodoID is the same ID the legacy to-do API returns.
type PersonalTodoID = wireids.TodoID

// PersonalTodoDelegation identifies the task in the same manager as the checklist item.
type PersonalTodoDelegation struct {
	TaskID assistantwire.TaskID `json:"task_id"`
}

// PersonalTodo is the individual checklist item. A historical item with task work can be read here and edited for
// scheduling, while its content and completion remain managed by the task.
type PersonalTodo struct {
	ID           PersonalTodoID   `json:"id"`
	Title        string           `json:"title"`
	Notes        string           `json:"notes"`
	CreatedAt    time.Time        `json:"created_at"`
	UpdatedAt    time.Time        `json:"updated_at"`
	DoneAt       PersonalTodoTime `json:"done_at,omitzero"`
	DueAt        PersonalTodoTime `json:"due_at,omitzero"`
	DueDate      string           `json:"due_date,omitempty"`
	RemindAt     PersonalTodoTime `json:"remind_at,omitzero"`
	RemindedAt   PersonalTodoTime `json:"reminded_at,omitzero"`
	Priority     string           `json:"priority,omitempty"`
	SomedayUntil PersonalTodoTime `json:"someday_until,omitzero"`
	RestoredAt   PersonalTodoTime `json:"restored_at,omitzero"`
	ScheduleOnly bool             `json:"schedule_only,omitempty"`
}

// PersonalTodoPlan is the optional scheduling part of a write. Omitted fields keep their stored values. Null clears
// the reminder, or the due date when supplied as due_at or due_date.
type PersonalTodoPlan struct {
	DueAt    TodoDateInput `json:"due_at,omitzero"`
	DueDate  TodoDateInput `json:"due_date,omitzero"`
	RemindAt TodoDateInput `json:"remind_at,omitzero"`
	Priority *string       `json:"priority"`
}

// PersonalTodoEdit changes the supplied fields of one item.
type PersonalTodoEdit struct {
	PersonalTodoPlan
	Title *string                `json:"title"`
	Notes *string                `json:"notes"`
	Done  PersonalTodoCompletion `json:"done,omitzero"`
}

// ReminderExternalID is the identifier Apple Reminders gives an item.
type ReminderExternalID string

// ImportedReminder is the module's request item in the Apple Reminders batch format.
type ImportedReminder struct {
	ExternalID ReminderExternalID `json:"external_id"`
	Title      string             `json:"title"`
	Notes      string             `json:"notes"`
	DueAt      TodoDateInput      `json:"due_at,omitzero"`
	DueDate    TodoDateInput      `json:"due_date,omitzero"`
}

// ReminderImportResult counts what happened to the items in one import batch.
type ReminderImportResult struct {
	Created   int `json:"created"`
	Updated   int `json:"updated"`
	Unchanged int `json:"unchanged"`
	Skipped   int `json:"skipped"`
}

var (
	ErrPersonalTodoNotFound    = errors.New("personal to-do not found")
	ErrPersonalTodoInvalid     = errors.New("invalid personal to-do input")
	ErrPersonalTodoConflict    = errors.New("personal to-do operation conflicts with its current state")
	ErrPersonalTodoUnavailable = errors.New("personal to-do ledger unavailable")
)
