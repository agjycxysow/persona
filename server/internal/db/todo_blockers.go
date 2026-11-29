package db

import (
	"context"
	"errors"
	"fmt"
	"strings"
	"time"

	"github.com/jackc/pgx/v5"
)

const (
	// TodoBlockerStateActive indicates a blocker edge is currently blocking its to-do.
	TodoBlockerStateActive = "active"
	// TodoBlockerStateResolved indicates the blocker condition was satisfied by ground-truth state.
	TodoBlockerStateResolved = "resolved"
	// TodoBlockerStateCancelled indicates the blocker edge was explicitly cancelled.
	TodoBlockerStateCancelled = "cancelled"
)

// TodoBlockerRow persists one pull-based blocker edge for a to-do under todos_v2 (#15731).
type TodoBlockerRow struct {
	ID            string
	TodoID        string
	Kind          string
	TargetRef     string
	ConditionJSON string
	State         string
	Attempts      int
	CreatedAt     time.Time
	UpdatedAt     time.Time
	ResolvedAt    *time.Time
}

const todoBlockerCols = `id, todo_id, kind, target_ref, condition_json, state, attempts, created_at, updated_at, resolved_at`

func scanTodoBlocker(row pgx.Row) (*TodoBlockerRow, error) {
	var r TodoBlockerRow
	err := row.Scan(
		&r.ID,
		&r.TodoID,
		&r.Kind,
		&r.TargetRef,
		&r.ConditionJSON,
		&r.State,
		&r.Attempts,
		&r.CreatedAt,
		&r.UpdatedAt,
		&r.ResolvedAt,
	)
	if err != nil {
		return nil, err
	}
	return &r, nil
}

func scanTodoBlockerRows(rows pgx.Rows) ([]TodoBlockerRow, error) {
	var out []TodoBlockerRow
	for rows.Next() {
		r, err := scanTodoBlocker(rows)
		if err != nil {
			return nil, err
		}
		out = append(out, *r)
	}
	if err := rows.Err(); err != nil {
		return nil, err
	}
	return out, nil
}

// UpsertTodoBlocker inserts or updates a persistent blocker edge by its primary key id.
func (d *DB) UpsertTodoBlocker(ctx context.Context, r TodoBlockerRow) (*TodoBlockerRow, error) {
	return upsertTodoBlocker(ctx, d.pool, r)
}

func upsertTodoBlocker(ctx context.Context, q queryRower, r TodoBlockerRow) (*TodoBlockerRow, error) {
	return writeTodoBlocker(ctx, q, r, `DO UPDATE SET
		todo_id = EXCLUDED.todo_id,
		kind = EXCLUDED.kind,
		target_ref = EXCLUDED.target_ref,
		condition_json = EXCLUDED.condition_json,
		state = EXCLUDED.state,
		attempts = EXCLUDED.attempts,
		updated_at = EXCLUDED.updated_at,
		resolved_at = EXCLUDED.resolved_at,
		wake_pending = false`)
}

// EnsureTodoBlocker inserts a missing blocker without reactivating a row that has already ended.
func (d *DB) EnsureTodoBlocker(ctx context.Context, r TodoBlockerRow) (*TodoBlockerRow, error) {
	row, err := writeTodoBlocker(ctx, d.pool, r, "DO NOTHING")
	if errors.Is(err, pgx.ErrNoRows) {
		return nil, nil
	}
	return row, err
}

func writeTodoBlocker(ctx context.Context, q queryRower, r TodoBlockerRow, onConflict string) (*TodoBlockerRow, error) {
	r.ID = strings.TrimSpace(r.ID)
	r.TodoID = strings.TrimSpace(r.TodoID)
	r.Kind = strings.TrimSpace(r.Kind)
	r.TargetRef = strings.TrimSpace(r.TargetRef)
	if r.ID == "" || r.TodoID == "" || r.Kind == "" || r.TargetRef == "" {
		return nil, fmt.Errorf("todo_blockers: id, todo_id, kind, and target_ref are required")
	}
	r.ConditionJSON = strings.TrimSpace(r.ConditionJSON)
	if r.ConditionJSON == "" {
		r.ConditionJSON = "{}"
	}
	r.State = strings.TrimSpace(r.State)
	if r.State == "" {
		r.State = TodoBlockerStateActive
	}
	if r.Attempts < 0 {
		r.Attempts = 0
	}
	if r.CreatedAt.IsZero() {
		r.CreatedAt = time.Now().UTC()
	}
	if r.UpdatedAt.IsZero() {
		r.UpdatedAt = r.CreatedAt
	}

	return scanTodoBlocker(q.QueryRow(ctx, `INSERT INTO todo_blockers (
		id, todo_id, kind, target_ref, condition_json, state, attempts, created_at, updated_at, resolved_at
	) VALUES (
		$1, $2, $3, $4, $5, $6, $7, $8, $9, $10
	) ON CONFLICT (id) `+onConflict+` RETURNING `+todoBlockerCols,
		r.ID, r.TodoID, r.Kind, r.TargetRef, r.ConditionJSON, r.State, r.Attempts, r.CreatedAt, r.UpdatedAt, r.ResolvedAt,
	))
}

// ListActiveTodoBlockers returns all active blocker edges ordered deterministically by creation time and id.
func (d *DB) ListActiveTodoBlockers(ctx context.Context) ([]TodoBlockerRow, error) {
	rows, err := d.pool.Query(ctx,
		`SELECT `+todoBlockerCols+` FROM todo_blockers WHERE state = $1 ORDER BY created_at ASC, id ASC`,
		TodoBlockerStateActive)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	return scanTodoBlockerRows(rows)
}

// ListTodoReadinessBlockers includes resolved PR bindings to account for waits kept on approved plans.
func (d *DB) ListTodoReadinessBlockers(ctx context.Context, todoIDs []string) ([]TodoBlockerRow, error) {
	rows, err := d.pool.Query(ctx, `SELECT `+todoBlockerCols+` FROM todo_blockers
		WHERE todo_id = ANY($1) AND kind <> 'merge_train' AND (state = 'active' OR kind = 'external_pr')
		ORDER BY created_at ASC, id ASC`, todoIDs)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	return scanTodoBlockerRows(rows)
}

// ListTodoBlockersByTodo returns all blocker edges (any state) attached to todoID.
func (d *DB) ListTodoBlockersByTodo(ctx context.Context, todoID string) ([]TodoBlockerRow, error) {
	return listTodoBlockersByTodo(ctx, d.pool, todoID, false)
}

func listTodoBlockersByTodo(ctx context.Context, q rowQuerier, todoID string, lock bool) ([]TodoBlockerRow, error) {
	query := `SELECT ` + todoBlockerCols + ` FROM todo_blockers WHERE todo_id = $1 ORDER BY created_at ASC, id ASC`
	if lock {
		query += ` FOR UPDATE`
	}
	rows, err := q.Query(ctx, query, strings.TrimSpace(todoID))
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	return scanTodoBlockerRows(rows)
}

// ListActiveTodoBlockersByTarget returns all active blocker edges waiting on targetRef
// using case-insensitive matching so mixed-case PR URLs hit the event-driven fast path.
func (d *DB) ListActiveTodoBlockersByTarget(ctx context.Context, targetRef string) ([]TodoBlockerRow, error) {
	rows, err := d.pool.Query(ctx,
		`SELECT `+todoBlockerCols+` FROM todo_blockers WHERE LOWER(target_ref) = LOWER($1) AND state = $2 ORDER BY created_at ASC, id ASC`,
		strings.TrimSpace(targetRef), TodoBlockerStateActive)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	return scanTodoBlockerRows(rows)
}

// ResolveTodoBlocker marks an active blocker as resolved. A missing or changed row returns nil.
func (d *DB) ResolveTodoBlocker(ctx context.Context, id string, at time.Time) (*TodoBlockerRow, error) {
	if at.IsZero() {
		at = time.Now().UTC()
	}
	row, err := scanTodoBlocker(d.pool.QueryRow(ctx, `UPDATE todo_blockers
		SET state = $2,
		    updated_at = $3,
		    resolved_at = COALESCE(resolved_at, $3)
		WHERE id = $1 AND state = 'active'
		RETURNING `+todoBlockerCols,
		strings.TrimSpace(id), TodoBlockerStateResolved, at))
	if errors.Is(err, pgx.ErrNoRows) {
		return nil, nil
	}
	return row, err
}

// CancelTodoBlocker marks an active blocker as cancelled. A missing or changed row returns nil.
func (d *DB) CancelTodoBlocker(ctx context.Context, id string, at time.Time) (*TodoBlockerRow, error) {
	return cancelTodoBlocker(ctx, d.pool, id, at)
}

func cancelTodoBlocker(ctx context.Context, q queryRower, id string, at time.Time) (*TodoBlockerRow, error) {
	if at.IsZero() {
		at = time.Now().UTC()
	}
	row, err := scanTodoBlocker(q.QueryRow(ctx, `UPDATE todo_blockers
		SET state = $2,
		    updated_at = $3,
		    resolved_at = COALESCE(resolved_at, $3)
		WHERE id = $1 AND state = 'active'
		RETURNING `+todoBlockerCols,
		strings.TrimSpace(id), TodoBlockerStateCancelled, at))
	if errors.Is(err, pgx.ErrNoRows) {
		return nil, nil
	}
	return row, err
}

// IncrementTodoBlockerAttempts atomically increments the attempt counter for an active blocker.
// A missing or changed row returns nil.
func (d *DB) IncrementTodoBlockerAttempts(ctx context.Context, id string, at time.Time) (*TodoBlockerRow, error) {
	if at.IsZero() {
		at = time.Now().UTC()
	}
	row, err := scanTodoBlocker(d.pool.QueryRow(ctx, `UPDATE todo_blockers
		SET attempts = attempts + 1,
		    updated_at = $2
		WHERE id = $1 AND state = 'active'
		RETURNING `+todoBlockerCols,
		strings.TrimSpace(id), at))
	if errors.Is(err, pgx.ErrNoRows) {
		return nil, nil
	}
	return row, err
}

// FinishTodoBlockerWithWake ends the wait and records the replayable receipt in one statement.
// An observation evaluated against an older wait cannot settle the row after it was rebound.
func (d *DB) FinishTodoBlockerWithWake(ctx context.Context, id string, observedAt *time.Time, cancelled bool, at time.Time) (*TodoBlockerRow, error) {
	state := TodoBlockerStateResolved
	if cancelled {
		state = TodoBlockerStateCancelled
	}
	row, err := scanTodoBlocker(d.pool.QueryRow(ctx, `UPDATE todo_blockers
		SET state = $2, updated_at = $3, resolved_at = $3, wake_pending = true
		WHERE id = $1 AND state = 'active' AND ($4::timestamptz IS NULL OR updated_at = $4)
		RETURNING `+todoBlockerCols, id, state, at, observedAt))
	if errors.Is(err, pgx.ErrNoRows) {
		return nil, nil
	}
	return row, err
}

// PendingTodoBlockerWakes returns the newest live receipt per to-do. Retired merge-train receipts stay inert.
func (d *DB) PendingTodoBlockerWakes(ctx context.Context) ([]TodoBlockerRow, error) {
	rows, err := d.pool.Query(ctx, `SELECT DISTINCT ON (todo_id) `+todoBlockerCols+`
		FROM todo_blockers WHERE wake_pending AND kind <> 'merge_train' AND state <> 'active'
		ORDER BY todo_id, resolved_at DESC, id DESC`)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	return scanTodoBlockerRows(rows)
}

// AckTodoBlockerWake retires this receipt and any earlier receipts for the same to-do.
func (d *DB) AckTodoBlockerWake(ctx context.Context, row TodoBlockerRow) error {
	_, err := d.pool.Exec(ctx, `UPDATE todo_blockers SET wake_pending = false
		WHERE todo_id = $1 AND wake_pending AND state <> 'active' AND (resolved_at, id) <= ($2, $3)`,
		row.TodoID, row.ResolvedAt, row.ID)
	return err
}
