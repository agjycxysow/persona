// Package statestore loads and commits to-do state for the assistant manager.
//
//persona:layer application
package statestore

import (
	"context"
	"time"

	"github.com/jackc/pgx/v5"

	"github.com/nwverse/persona/server/internal/assistant/todo/state"
	"github.com/nwverse/persona/server/internal/assistant/todo/state/stateadapt"
	"github.com/nwverse/persona/server/internal/db"
	"github.com/nwverse/persona/server/internal/domainkit/opt"
	"github.com/nwverse/persona/server/internal/domainkit/outcome"
)

// Observation binds the decoded state to the database version from which it was read.
type Observation struct {
	row      db.TodoStateRow
	snapshot state.Snapshot
}

// Read restores the canonical state or derives either missing axis at the manager's observation time.
func Read(ctx context.Context, database *db.DB, id string, at time.Time) (Observation, error) {
	row, err := database.ReadTodoState(ctx, id)
	if err != nil {
		return Observation{}, err
	}
	var completion state.LegacyCompletion
	var activity state.LegacyActivity
	if row.State.Lifecycle == "" || row.State.ExecutionState == "" {
		legacy := row.Legacy
		seen := legacy.DoneAt != nil && legacy.SeenAt != nil && !legacy.SeenAt.Before(*legacy.DoneAt)
		someday := legacy.SomedayUntil != nil && at.Before(*legacy.SomedayUntil)
		completion = stateadapt.LegacyCompletion(legacy.DoneAt != nil, legacy.DoneBy, seen, legacy.StartError)
		activity = stateadapt.LegacyActivity(someday, row.SupervisionState, id, string(row.SupervisionReview))
	}
	snapshot, err := stateadapt.Restore(stateadapt.Record(row.State), completion, activity)
	if err != nil {
		return Observation{}, err
	}
	return Observation{row: row, snapshot: snapshot}, nil
}

// Snapshot is the state observed with this write guard.
func (o Observation) Snapshot() state.Snapshot { return o.snapshot }

// Legacy is the compatibility projection at the time of the observation. A manager changes it as prescribed by the
// legacy operation, including its existing completion author, reason, scheduling and acknowledgement semantics.
func (o Observation) Legacy() db.TodoStateLegacy { return o.row.Legacy }

// TransitionLifecycle stages a lifecycle transition and the matching legacy projection in the caller's transaction.
func TransitionLifecycle(ctx context.Context, tx pgx.Tx, observed Observation, next state.TodoLifecycle, legacy db.TodoStateProjection) (state.Fail, error) {
	return write(ctx, tx, observed, state.TransitionLifecycle(observed.snapshot, observed.snapshot, next), legacy)
}

// TransitionExecution stages an execution transition with its explicit answer guard and matching legacy projection.
func TransitionExecution(ctx context.Context, tx pgx.Tx, observed Observation, next state.ExecutionState, answer opt.Option[state.AskID], legacy db.TodoStateProjection) (state.Fail, error) {
	return write(ctx, tx, observed, state.TransitionExecution(observed.snapshot, observed.snapshot, next, answer), legacy)
}

func write(ctx context.Context, tx pgx.Tx, observed Observation, change outcome.Of[state.Snapshot, state.Fail], legacy db.TodoStateProjection) (state.Fail, error) {
	next, failure := outcome.Unpack(change)
	if failure != nil {
		return failure, nil
	}
	return nil, db.WriteTodoStateTx(ctx, tx, observed.row, db.TodoStateRecord(stateadapt.Store(next)), legacy)
}
