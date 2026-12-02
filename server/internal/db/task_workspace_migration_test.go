package db

import (
	"bytes"
	"errors"
	"io/fs"
	"path"
	"slices"
	"testing"

	"github.com/jackc/pgx/v5/pgconn"
)

func TestTaskWorkspaceMigration(t *testing.T) {
	const table = "tw_attention_prefs"
	files, err := fs.Glob(migrations, "migrations/manager/*_task_workspace.sql")
	if err != nil || len(files) != 1 {
		t.Fatalf("task workspace manager migration: %v, %v", files, err)
	}
	if !slices.Contains(ManagerTables(), table) || slices.Contains(HubTables(), table) {
		t.Fatalf("%s must belong to the manager set", table)
	}
	version, err := migrationVersion(path.Base(files[0]))
	if err != nil {
		t.Fatal(err)
	}
	ctx := t.Context()
	d, err := Attach(ctx, freshDatabase(t), ManagerSet)
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(d.Close)
	if err := d.migrateFrom(ctx, buildOf(t, func(v int64) bool { return v < version }, nil)); err != nil {
		t.Fatal(err)
	}
	if _, err := d.pool.Exec(ctx, `INSERT INTO todos (id, title) VALUES ('legacy-item', 'An existing to-do')`); err != nil {
		t.Fatal(err)
	}
	const readTodo = `SELECT to_jsonb(todos) FROM todos WHERE id = 'legacy-item'`
	var before, after []byte
	if err := d.pool.QueryRow(ctx, readTodo).Scan(&before); err != nil {
		t.Fatal(err)
	}
	wantTables := append(tablesOf(t, d), table)
	slices.Sort(wantTables)
	if err := d.migrateFrom(ctx, buildOf(t, func(v int64) bool { return v <= version }, nil)); err != nil {
		t.Fatal(err)
	}
	if got := tablesOf(t, d); !slices.Equal(got, wantTables) {
		t.Fatalf("tables after upgrade = %v, want %v", got, wantTables)
	}
	if err := d.pool.QueryRow(ctx, readTodo).Scan(&after); err != nil || !bytes.Equal(before, after) {
		t.Fatalf("legacy row after upgrade = %s, want %s, err = %v", after, before, err)
	}
	const insert = `INSERT INTO tw_attention_prefs (singleton, digest_window_minutes) VALUES ($1, $2)`
	if _, err := d.pool.Exec(ctx, insert, true, 30); err != nil {
		t.Fatal(err)
	}
	for _, tc := range []struct {
		singleton bool
		minutes   int
		sqlState  string
	}{
		{true, 45, "23514"},
		{false, 30, "23514"},
		{true, 60, "23505"},
	} {
		_, err := d.pool.Exec(ctx, insert, tc.singleton, tc.minutes)
		var pgErr *pgconn.PgError
		if !errors.As(err, &pgErr) || pgErr.Code != tc.sqlState {
			t.Errorf("insert (%v, %d) = %v, want SQLSTATE %s", tc.singleton, tc.minutes, err, tc.sqlState)
		}
	}
}
