package db

import (
	"bytes"
	"io/fs"
	"path"
	"slices"
	"testing"
	"time"
)

func TestPersonalTodoMigration(t *testing.T) {
	files, err := fs.Glob(migrations, "migrations/manager/*_personal_todos.sql")
	if err != nil || len(files) != 1 {
		t.Fatalf("personal to-do manager migration: %v, %v", files, err)
	}
	if !slices.Contains(ManagerTables(), "pt_items") || slices.Contains(HubTables(), "pt_items") {
		t.Fatal("pt_items must belong to the manager")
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
	if _, err := d.pool.Exec(ctx, `INSERT INTO todos (id, title) VALUES ('legacy-item', 'An existing note')`); err != nil {
		t.Fatal(err)
	}
	const read = `SELECT to_jsonb(todos) FROM todos WHERE id = 'legacy-item'`
	var before, after []byte
	if err := d.pool.QueryRow(ctx, read).Scan(&before); err != nil {
		t.Fatal(err)
	}
	now := time.Now().UTC()
	row := TodoRow{ID: "personal-item", Title: "Buy milk", CreatedAt: now, UpdatedAt: now}
	if err := d.CreatePersonalTodo(ctx, row); err == nil {
		t.Fatal("capture succeeded without its membership table")
	}
	var exists bool
	if err := d.pool.QueryRow(ctx, `SELECT EXISTS (SELECT 1 FROM todos WHERE id = $1)`, row.ID).Scan(&exists); err != nil || exists {
		t.Fatalf("failed capture left a todo: %v, %v", exists, err)
	}
	if err := d.migrateFrom(ctx, buildOf(t, func(v int64) bool { return v <= version }, nil)); err != nil {
		t.Fatal(err)
	}
	if err := d.pool.QueryRow(ctx, read).Scan(&after); err != nil || !bytes.Equal(before, after) {
		t.Fatalf("legacy row after upgrade = %s, want %s, err = %v", after, before, err)
	}
	if err := d.CreatePersonalTodo(ctx, row); err != nil {
		t.Fatal(err)
	}
	ids := []string{"legacy-item", row.ID}
	captures, err := d.PersonalTodoCaptures(ctx, ids)
	if err != nil || len(captures) != 1 || !captures[row.ID] {
		t.Fatalf("personal captures = %v, err = %v", captures, err)
	}
	if _, err := d.pool.Exec(ctx, `DELETE FROM todos WHERE id = $1`, row.ID); err != nil {
		t.Fatal(err)
	}
	if captures, err := d.PersonalTodoCaptures(ctx, ids); err != nil || len(captures) != 0 {
		t.Fatalf("captures after deletion = %v, err = %v", captures, err)
	}
}
