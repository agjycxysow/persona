package db

import (
	"context"

	"github.com/jackc/pgx/v5"
)

// CreatePersonalTodo commits the to-do and its personal checklist membership together.
func (d *DB) CreatePersonalTodo(ctx context.Context, t TodoRow) error {
	return d.Transaction(ctx, func(tx pgx.Tx) error {
		if err := CreateTodoTx(ctx, tx, t); err != nil {
			return err
		}
		_, err := tx.Exec(ctx, `INSERT INTO pt_items (todo_id) VALUES ($1)`, t.ID)
		return err
	})
}

// PersonalTodoCaptures returns the requested to-dos captured through the personal checklist.
func (d *DB) PersonalTodoCaptures(ctx context.Context, ids []string) (map[string]bool, error) {
	rows, err := d.pool.Query(ctx, `SELECT todo_id FROM pt_items WHERE todo_id = ANY($1)`, ids)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	out := make(map[string]bool)
	for rows.Next() {
		var id string
		if err := rows.Scan(&id); err != nil {
			return nil, err
		}
		out[id] = true
	}
	return out, rows.Err()
}
