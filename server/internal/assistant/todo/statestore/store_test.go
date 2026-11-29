package statestore_test

import (
	"errors"
	"os"
	"testing"
	"time"

	"github.com/jackc/pgx/v5"

	"github.com/nwverse/persona/server/internal/assistant/todo/state"
	"github.com/nwverse/persona/server/internal/assistant/todo/statestore"
	"github.com/nwverse/persona/server/internal/db"
	"github.com/nwverse/persona/server/internal/db/dbtest"
	"github.com/nwverse/persona/server/internal/domainkit/domaintest"
	"github.com/nwverse/persona/server/internal/domainkit/opt"
)

func TestMain(m *testing.M) { os.Exit(dbtest.Main(m)) }

func TestTodoStateStoreTransitions(t *testing.T) {
	url := os.Getenv(dbtest.Env)
	if url == "" {
		t.Skip(dbtest.Env + " not set")
	}
	ctx := t.Context()
	d, err := db.Open(ctx, url, db.ManagerSet)
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(d.Close)

	const id = "state-store-transitions"
	at := time.Date(2026, 11, 29, 9, 0, 0, 0, time.UTC)
	if err := d.CreateTodo(ctx, db.TodoRow{ID: id, Title: "Check the change", CreatedAt: at, UpdatedAt: at}); err != nil {
		t.Fatal(err)
	}
	if _, err := d.FailTodo(ctx, id, "Launch failed", at); err != nil {
		t.Fatal(err)
	}
	if _, err := d.SeeTodo(ctx, id, nil); err != nil {
		t.Fatal(err)
	}
	before, err := statestore.Read(ctx, d, id, at)
	if err != nil {
		t.Fatal(err)
	}
	epochs := domaintest.Ok(t, state.ParseEpochs(0, 0, 0))
	want := domaintest.Ok(t, state.RestoreSnapshot(state.TodoLifecycleOpen(), state.ExecutionStateStartFailed(), epochs))
	if before.Snapshot() != want {
		t.Fatal("legacy launch failure did not restore as open/start_failed")
	}

	legacy := before.Legacy()
	legacy.DoneAt, legacy.StartError, legacy.AutoSeenUndone = nil, "", false
	retry := at.Add(time.Minute)
	legacy.ReopenedAt, legacy.UpdatedAt = &retry, retry
	projection := db.TodoStateProjection{Todo: legacy}

	err = d.Transaction(ctx, func(tx pgx.Tx) error {
		failure, err := statestore.TransitionExecution(ctx, tx, before, state.ExecutionStateQueued(), opt.None[state.AskID](), projection)
		if failure != nil {
			t.Fatalf("retry was refused: %s", domaintest.Describe(failure))
		}
		return err
	})
	if err != nil {
		t.Fatal(err)
	}
	oldClient, err := d.GetTodo(ctx, id)
	if err != nil {
		t.Fatal(err)
	}
	if oldClient.DoneAt != nil || oldClient.StartError != "" || oldClient.AutoSeenUndone ||
		oldClient.ReopenedAt == nil || !oldClient.ReopenedAt.Equal(retry) {
		t.Fatalf("legacy retry projection = %+v", oldClient)
	}
	after, err := statestore.Read(ctx, d, id, retry)
	if err != nil {
		t.Fatal(err)
	}
	epochs = domaintest.Ok(t, state.ParseEpochs(0, 1, 0))
	want = domaintest.Ok(t, state.RestoreSnapshot(state.TodoLifecycleOpen(), state.ExecutionStateQueued(), epochs))
	if after.Snapshot() != want {
		t.Fatal("retry did not persist its new run epoch")
	}
	err = d.Transaction(ctx, func(tx pgx.Tx) error {
		failure, err := statestore.TransitionExecution(ctx, tx, before, state.ExecutionStateRunning(), opt.None[state.AskID](), projection)
		if failure != nil {
			t.Fatalf("expected a database conflict for a previously legal move, got %s", domaintest.Describe(failure))
		}
		return err
	})
	if !errors.Is(err, db.ErrTodoStateConflict) {
		t.Fatalf("late retry = %v, want the optimistic conflict", err)
	}
}
