package modapi

import (
	"context"
	"encoding/json"
	"time"

	"github.com/nwverse/persona/server/internal/wireids"
)

// WeeklyReviewPort is what the weekly-review module (internal/modules/weekly-review, #19125) reads and keeps through
// the core. Every method reads or writes the core's own ledgers; nothing here names the module's pages or rules.
type WeeklyReviewPort interface {
	// Location is the owner's time zone; Lang is the owner's language as an i18n code (zh-Hans, en, ja).
	Location(ctx context.Context) *time.Location
	Lang(ctx context.Context) string

	// Setting is what is stored for the module's setting, assistant.weekly_review (nil: never set). PutSetting
	// stores the owner's own change from a client, already checked by the module (nil: back to the defaults).
	Setting(ctx context.Context) json.RawMessage
	PutSetting(ctx context.Context, raw json.RawMessage) error

	// Load and Save keep the module's own records by key in the manager's database (Load answers nil for a key never
	// saved). The core stores them under its own namespace and never reads them.
	Load(ctx context.Context, key string) (json.RawMessage, error)
	Save(ctx context.Context, key string, raw json.RawMessage) error

	// Todos are all of the owner's to-dos and concerns as the manager keeps them, in no particular order.
	Todos(ctx context.Context) ([]WeeklyReviewTodo, error)
	// OwnerMessages are the moments in [from, to) at which the owner wrote to one of Persona's conversations, oldest
	// first. Only the times: no conversation, no text.
	OwnerMessages(ctx context.Context, from, to time.Time) ([]time.Time, error)
}

// WeeklyReviewTodoState is where a to-do stands for a review.
type WeeklyReviewTodoState string

const (
	WeeklyReviewTodoOpen      WeeklyReviewTodoState = "open"
	WeeklyReviewTodoDone      WeeklyReviewTodoState = "done"
	WeeklyReviewTodoCancelled WeeklyReviewTodoState = "cancelled"
)

// WeeklyReviewTodo is one to-do as a review reads it: Title is the owner's words as written, Project the
// knowledge-base project's slug ("" for none), Updated the last time anything about it changed, Closed when it was
// done or cancelled (zero while open). A to-do whose Agent never started counts as open until the owner closes it.
type WeeklyReviewTodo struct {
	ID      wireids.TodoID
	Title   string
	Project string
	State   WeeklyReviewTodoState
	Created time.Time
	Updated time.Time
	Closed  time.Time
}
