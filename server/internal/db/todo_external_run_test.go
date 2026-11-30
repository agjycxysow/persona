package db

import (
	"context"
	"errors"
	"testing"
	"time"

	"github.com/jackc/pgx/v5/pgconn"

	"github.com/nwverse/persona/server/internal/assistantwire"
)

func TestTodoExternalRunPersistenceAndUniqueness(t *testing.T) {
	d, ctx := open(t), context.Background()
	now := time.Now().UTC().Truncate(time.Microsecond)
	run := assistantwire.TodoExternalRun{
		Source: "workflow", RunID: "run-db-1", Status: assistantwire.TodoExternalRunStatusRunning,
		Summary: "Checks running", UpdatedAt: now,
	}
	if err := d.CreateTodo(ctx, TodoRow{ID: "external-a", Title: "Release A", CreatedAt: now, UpdatedAt: now, ExternalRun: &run}); err != nil {
		t.Fatal(err)
	}
	if err := d.CreateTodo(ctx, TodoRow{ID: "external-b", Title: "Release B", CreatedAt: now, UpdatedAt: now}); err != nil {
		t.Fatal(err)
	}
	_, err := d.pool.Exec(ctx, `UPDATE todos SET external_run = '[]'::jsonb WHERE id = $1`, "external-b")
	var pgErr *pgconn.PgError
	if !errors.As(err, &pgErr) || pgErr.ConstraintName != "todos_external_run_object" {
		t.Fatalf("array binding error = %v", err)
	}
	got, err := d.GetTodo(ctx, "external-a")
	if err != nil || got.ExternalRun == nil || got.ExternalRun.Source != "workflow" || got.ExternalRun.RunID != "run-db-1" {
		t.Fatalf("created run = %+v, %v", got, err)
	}
	done := run
	done.Status, done.Summary, done.UpdatedAt = assistantwire.TodoExternalRunStatusDone, "Checks passed", now.Add(time.Minute)
	updated, err := d.SetTodoExternalRun(ctx, "external-a", done, now.Add(2*time.Minute))
	if err != nil || updated.ExternalRun == nil || updated.ExternalRun.Status != assistantwire.TodoExternalRunStatusDone ||
		updated.ExternalRun.Summary != "Checks passed" {
		t.Fatalf("updated run = %+v, %v", updated, err)
	}
	if _, err := d.SetTodoExternalRun(ctx, "external-b", done, now.Add(3*time.Minute)); !errors.Is(err, ErrTodoExternalRunLinked) {
		t.Fatalf("duplicate run error = %v", err)
	}
	list, err := d.ListTodos(ctx)
	if err != nil {
		t.Fatal(err)
	}
	var found bool
	for _, row := range list {
		if row.ID == "external-a" {
			found = row.ExternalRun != nil && row.ExternalRun.Status == assistantwire.TodoExternalRunStatusDone
		}
	}
	if !found {
		t.Fatalf("list lost the external run: %+v", list)
	}
	cleared, err := d.ClearTodoExternalRun(ctx, "external-a", now.Add(4*time.Minute))
	if err != nil || cleared.ExternalRun != nil || cleared.ID != "external-a" {
		t.Fatalf("clear = %+v, %v", cleared, err)
	}
	stored, err := d.GetTodo(ctx, "external-a")
	if err != nil || stored.ExternalRun != nil {
		t.Fatalf("stored after clear = %+v, %v", stored, err)
	}
}
