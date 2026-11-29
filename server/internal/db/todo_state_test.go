package db

import (
	"errors"
	"reflect"
	"testing"
	"time"

	"github.com/jackc/pgx/v5"
)

func TestTodoStateMigrationUpgrade(t *testing.T) {
	d, err := Attach(t.Context(), freshDatabase(t), ManagerSet)
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(d.Close)

	before := buildOf(t, func(v int64) bool { return v != 20261129171134 }, nil)
	if err := d.migrateFrom(t.Context(), before); err != nil {
		t.Fatal(err)
	}

	at := time.Date(2026, 11, 29, 9, 0, 0, 0, time.UTC)
	if err := d.CreateTodo(t.Context(), TodoRow{
		ID: "legacy", Title: "Existing task", DoneAt: &at, DoneBy: DoneByReview, CreatedAt: at, UpdatedAt: at,
	}); err != nil {
		t.Fatal(err)
	}
	if _, err := d.SeeTodo(t.Context(), "legacy", &at); err != nil {
		t.Fatal(err)
	}
	if err := d.PutTodoSupervision(t.Context(), TodoSupervisionRow{
		TodoID: "legacy", State: "accepted", Supervisor: "assistant", UpdatedAt: at,
	}); err != nil {
		t.Fatal(err)
	}
	if err := d.migrateFrom(t.Context(), migrations); err != nil {
		t.Fatal(err)
	}

	got := readTodoState(t, d, "legacy")
	if got.State != (TodoStateRecord{}) || !sameMoment(got.Legacy.DoneAt, &at) ||
		!sameMoment(got.Legacy.SeenAt, &at) || got.Legacy.DoneBy != DoneByReview || got.SupervisionState != "accepted" {
		t.Fatalf("upgrade changed the legacy task: %+v", got)
	}

	// Old manager inserts still omit every FSM column after the upgrade.
	if err := d.CreateTodo(t.Context(), TodoRow{ID: "new-legacy", Title: "Quick note", CreatedAt: at, UpdatedAt: at}); err != nil {
		t.Fatal(err)
	}
	if got := readTodoState(t, d, "new-legacy"); got.State != (TodoStateRecord{}) {
		t.Fatalf("old insert materialized an FSM state: %+v", got.State)
	}
}

func TestTodoStateDualWrite(t *testing.T) {
	d := open(t)
	at := time.Date(2026, 11, 29, 9, 0, 0, 0, time.UTC)
	later := at.Add(time.Hour)
	wake := later.UnixNano()
	canWait := false
	for _, tc := range []struct {
		name       string
		state      TodoStateRecord
		legacy     TodoStateLegacy
		supervised string
	}{
		{
			name:   "someday",
			state:  TodoStateRecord{Lifecycle: "someday", ExecutionState: "idle"},
			legacy: TodoStateLegacy{SomedayUntil: &later, UpdatedAt: at},
		},
		{
			name:   "delivered",
			state:  TodoStateRecord{Lifecycle: "delivered", ExecutionState: "idle"},
			legacy: TodoStateLegacy{DoneAt: &at, DoneBy: DoneByReview, DoneReason: "Reviewed the work", UpdatedAt: at},
		},
		{
			name:   "accepted",
			state:  TodoStateRecord{Lifecycle: "closed", CloseReason: "accepted", ExecutionState: "idle"},
			legacy: TodoStateLegacy{DoneAt: &at, DoneBy: DoneByReview, SeenAt: &later, UpdatedAt: later},
		},
		{
			name:   "cancelled",
			state:  TodoStateRecord{Lifecycle: "cancelled", ExecutionState: "idle"},
			legacy: TodoStateLegacy{DoneAt: &at, DoneBy: DoneByCancelled, UpdatedAt: at},
		},
		{
			name:   "failed start",
			state:  TodoStateRecord{Lifecycle: "open", ExecutionState: "start_failed", RunEpoch: 2},
			legacy: TodoStateLegacy{DoneAt: &at, StartError: "Launch failed", UpdatedAt: at},
		},
		{
			name:   "reopen",
			state:  TodoStateRecord{Lifecycle: "open", ExecutionState: "idle", ReopenEpoch: 1},
			legacy: TodoStateLegacy{ReopenedAt: &at, UpdatedAt: at},
		},
		{
			name:       "ask cannot wait",
			state:      TodoStateRecord{Lifecycle: "open", ExecutionState: "waiting_owner", AskID: "ask-1", CanWait: &canWait},
			legacy:     TodoStateLegacy{AutoSeenUndone: true, UpdatedAt: at},
			supervised: "needs_user",
		},
		{
			name:       "external wait",
			state:      TodoStateRecord{Lifecycle: "open", ExecutionState: "waiting_external", WaitSource: "pull_request", WaitReference: "example/repo#1", Wake: "at_time", WakeAt: &wake},
			legacy:     TodoStateLegacy{UpdatedAt: at},
			supervised: "parked",
		},
	} {
		t.Run(tc.name, func(t *testing.T) {
			id := "dual-" + tc.name
			before := createTodoState(t, d, id, at)
			projection := TodoStateProjection{Todo: tc.legacy}
			if tc.supervised != "" {
				projection.Supervision = &TodoSupervisionRow{TodoID: id, State: tc.supervised, Supervisor: "assistant", UpdatedAt: at}
			}
			if err := d.WriteTodoState(t.Context(), before, tc.state, projection); err != nil {
				t.Fatal(err)
			}
			got := readTodoState(t, d, id)
			if !reflect.DeepEqual(got.State, tc.state) || got.SupervisionState != tc.supervised {
				t.Fatalf("canonical = %+v, supervision = %q, want %+v and %q", got.State, got.SupervisionState, tc.state, tc.supervised)
			}

			oldClient, err := d.GetTodo(t.Context(), id)
			if err != nil {
				t.Fatal(err)
			}
			want := tc.legacy
			if !sameMoment(oldClient.DoneAt, want.DoneAt) || !sameMoment(oldClient.SomedayUntil, want.SomedayUntil) ||
				!sameMoment(oldClient.SeenAt, want.SeenAt) || !sameMoment(oldClient.ReopenedAt, want.ReopenedAt) ||
				oldClient.DoneBy != want.DoneBy || oldClient.DoneReason != want.DoneReason || oldClient.StartError != want.StartError ||
				oldClient.AutoSeenUndone != want.AutoSeenUndone || !oldClient.UpdatedAt.Equal(want.UpdatedAt) {
				t.Fatalf("legacy = %+v, want %+v", oldClient, want)
			}
		})
	}
}

func TestTodoStateLegacyWriters(t *testing.T) {
	d := open(t)
	at := time.Date(2026, 11, 29, 9, 0, 0, 0, time.UTC)
	prior := createTodoState(t, d, "mixed", at)
	state := TodoStateRecord{Lifecycle: "open", ExecutionState: "waiting_agent_input", AskID: "ask-1", WaitActor: "owner", RunEpoch: 4}
	if err := d.WriteTodoState(t.Context(), prior, state, TodoStateProjection{Todo: prior.Legacy}); err != nil {
		t.Fatal(err)
	}
	later := at.Add(time.Hour)
	if _, err := d.SeeTodo(t.Context(), "mixed", &later); err != nil {
		t.Fatal(err)
	}
	if got := readTodoState(t, d, "mixed"); got.State != state || !sameMoment(got.Legacy.SeenAt, &later) {
		t.Fatalf("an unrelated receipt discarded canonical state: %+v", got)
	}
	if _, err := d.SetTodoSomeday(t.Context(), "mixed", &later); err != nil {
		t.Fatal(err)
	}
	if got := readTodoState(t, d, "mixed"); got.State.Lifecycle != "" ||
		got.State.ExecutionState != "waiting_agent_input" || got.State.AskID != "ask-1" ||
		!sameMoment(got.Legacy.SomedayUntil, &later) {
		t.Fatalf("legacy Someday did not replace just the lifecycle: %+v", got)
	}
	if err := d.PutTodoSupervision(t.Context(), TodoSupervisionRow{
		TodoID: "mixed", Supervisor: "assistant", State: "pending_review", UpdatedAt: later,
	}); err != nil {
		t.Fatal(err)
	}
	if got := readTodoState(t, d, "mixed"); got.State.ExecutionState != "" || got.State.AskID != "" ||
		got.State.RunEpoch != 4 || got.SupervisionState != "pending_review" {
		t.Fatalf("legacy supervision did not invalidate execution: %+v", got)
	}

	prior = createTodoState(t, d, "delivery", at)
	projection := TodoStateProjection{Todo: TodoStateLegacy{DoneAt: &at, DoneBy: DoneByReview, UpdatedAt: at}}
	if err := d.WriteTodoState(t.Context(), prior, TodoStateRecord{Lifecycle: "delivered", ExecutionState: "idle"}, projection); err != nil {
		t.Fatal(err)
	}
	if _, err := d.SeeTodo(t.Context(), "delivery", &later); err != nil {
		t.Fatal(err)
	}
	if got := readTodoState(t, d, "delivery"); got.State.Lifecycle != "" || !sameMoment(got.Legacy.SeenAt, &later) {
		t.Fatalf("legacy acknowledgement did not become authoritative: %+v", got)
	}
}

func TestTodoStateGuardConflicts(t *testing.T) {
	d := open(t)
	at := time.Date(2026, 11, 29, 9, 0, 0, 0, time.UTC)
	for _, tc := range []struct {
		name   string
		change func(id string, prior TodoStateRow) error
	}{
		{"another canonical ask", func(_ string, prior TodoStateRow) error {
			canWait := false
			next := TodoStateRecord{Lifecycle: "open", ExecutionState: "waiting_owner", AskID: "new", CanWait: &canWait}
			return d.WriteTodoState(t.Context(), prior, next, TodoStateProjection{Todo: prior.Legacy})
		}},
		{"another supervision round", func(id string, _ TodoStateRow) error {
			return d.PutTodoSupervision(t.Context(), TodoSupervisionRow{
				TodoID: id, Supervisor: "assistant", State: "pending_review", Round: 2, UpdatedAt: at,
			})
		}},
		{"another repository revision", func(id string, _ TodoStateRow) error {
			_, err := d.pool.Exec(t.Context(), `INSERT INTO todo_repository_sets (todo_id, revision) VALUES ($1, 1)`, id)
			return err
		}},
		{"a legacy receipt", func(id string, _ TodoStateRow) error {
			_, err := d.SeeTodo(t.Context(), id, &at)
			return err
		}},
	} {
		t.Run(tc.name, func(t *testing.T) {
			id := "stale-" + tc.name
			prior := createTodoState(t, d, id, at)
			if err := tc.change(id, prior); err != nil {
				t.Fatal(err)
			}
			current := readTodoState(t, d, id)
			next := TodoStateRecord{Lifecycle: "closed", CloseReason: "user_done", ExecutionState: "idle"}
			projection := TodoStateProjection{Todo: TodoStateLegacy{DoneAt: &at, UpdatedAt: at}}
			if err := d.WriteTodoState(t.Context(), prior, next, projection); !errors.Is(err, ErrTodoStateConflict) {
				t.Fatalf("stale write = %v, want conflict", err)
			}
			if got := readTodoState(t, d, id); !reflect.DeepEqual(got, current) {
				t.Fatalf("stale write changed the row: %+v, was %+v", got, current)
			}
		})
	}
}

func TestTodoStateConcurrentWrite(t *testing.T) {
	d := open(t)
	other := connectTestDB(t)
	at := time.Date(2026, 11, 29, 9, 0, 0, 0, time.UTC)
	before := createTodoState(t, d, "concurrent", at)
	next := TodoStateRecord{Lifecycle: "open", ExecutionState: "queued", RunEpoch: 1}
	errs := make(chan error, 2)
	for _, writer := range []*DB{d, other} {
		go func() {
			errs <- writer.WriteTodoState(t.Context(), before, next, TodoStateProjection{Todo: before.Legacy})
		}()
	}
	var successes, conflicts int
	for range 2 {
		switch err := <-errs; {
		case err == nil:
			successes++
		case errors.Is(err, ErrTodoStateConflict):
			conflicts++
		default:
			t.Fatal(err)
		}
	}
	if successes != 1 || conflicts != 1 {
		t.Fatalf("writes = %d success, %d conflicts", successes, conflicts)
	}
	if got := readTodoState(t, d, "concurrent"); got.State != next || got.revision != 1 {
		t.Fatalf("one write should have committed: %+v", got)
	}
}

func TestTodoStateRollback(t *testing.T) {
	d := open(t)
	at := time.Date(2026, 11, 29, 9, 0, 0, 0, time.UTC)
	before := createTodoState(t, d, "invalid-wait", at)
	ledger := TodoSupervisionRow{TodoID: before.id, State: "needs_user", Supervisor: "assistant", UpdatedAt: at}
	next := TodoStateRecord{Lifecycle: "open", ExecutionState: "waiting_owner", AskID: "ask-1"}
	projection := TodoStateProjection{Todo: TodoStateLegacy{DoneAt: &at, UpdatedAt: at}, Supervision: &ledger}
	if err := d.WriteTodoState(t.Context(), before, next, projection); err == nil {
		t.Fatal("missing explicit can_wait was accepted")
	}
	if got := readTodoState(t, d, before.id); !reflect.DeepEqual(got, before) {
		t.Fatalf("refused write changed canonical or legacy state: %+v", got)
	}

	reject := errors.New("caller refused the operation")
	next = TodoStateRecord{Lifecycle: "closed", CloseReason: "user_done", ExecutionState: "idle"}
	err := d.Transaction(t.Context(), func(tx pgx.Tx) error {
		if err := WriteTodoStateTx(t.Context(), tx, before, next, projection); err != nil {
			return err
		}
		return reject
	})
	if !errors.Is(err, reject) {
		t.Fatalf("transaction error = %v", err)
	}
	if got := readTodoState(t, d, before.id); !reflect.DeepEqual(got, before) {
		t.Fatalf("aborted transaction changed canonical or legacy state: %+v", got)
	}
}

func createTodoState(t *testing.T, d *DB, id string, at time.Time) TodoStateRow {
	t.Helper()
	if err := d.CreateTodo(t.Context(), TodoRow{ID: id, Title: "Check the plan", CreatedAt: at, UpdatedAt: at}); err != nil {
		t.Fatal(err)
	}
	return readTodoState(t, d, id)
}

func readTodoState(t *testing.T, d *DB, id string) TodoStateRow {
	t.Helper()
	row, err := d.ReadTodoState(t.Context(), id)
	if err != nil {
		t.Fatal(err)
	}
	return row
}
