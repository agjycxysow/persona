package db

import (
	"context"
	"encoding/json"
	"errors"
	"time"

	"github.com/jackc/pgx/v5"
	"github.com/jackc/pgx/v5/pgconn"

	"github.com/nwverse/persona/server/internal/assistantwire"
)

const todoExternalRunIdentity = "todos_external_run_identity"

func externalRunParam(run *assistantwire.TodoExternalRun) (any, error) {
	if run == nil {
		return nil, nil
	}
	return json.Marshal(run)
}

// SetTodoExternalRun replaces the to-do's generic run binding and moves updated_at to at.
func (d *DB) SetTodoExternalRun(ctx context.Context, id string, run assistantwire.TodoExternalRun, at time.Time) (*TodoRow, error) {
	raw, err := externalRunParam(&run)
	if err != nil {
		return nil, err
	}
	var out TodoRow
	err = d.pool.QueryRow(ctx, `UPDATE todos SET external_run = $2, updated_at = $3 WHERE id = $1 RETURNING `+todoColumns,
		id, raw, at).Scan(todoDest(&out)...)
	if errors.Is(err, pgx.ErrNoRows) {
		return nil, ErrTodoNotFound
	}
	var pgErr *pgconn.PgError
	if errors.As(err, &pgErr) && pgErr.Code == "23505" && pgErr.ConstraintName == todoExternalRunIdentity {
		return nil, ErrTodoExternalRunLinked
	}
	if err != nil {
		return nil, err
	}
	return &out, nil
}

// ClearTodoExternalRun removes the binding. An open to-do moves updated_at to at; a closed one keeps its time.
func (d *DB) ClearTodoExternalRun(ctx context.Context, id string, at time.Time) (*TodoRow, error) {
	var out TodoRow
	err := d.pool.QueryRow(ctx, `UPDATE todos
		SET external_run = NULL,
		    updated_at = CASE WHEN done_at IS NULL THEN $2 ELSE updated_at END
		WHERE id = $1 RETURNING `+todoColumns, id, at).Scan(todoDest(&out)...)
	if errors.Is(err, pgx.ErrNoRows) {
		return nil, ErrTodoNotFound
	}
	if err != nil {
		return nil, err
	}
	return &out, nil
}
