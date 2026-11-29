package assistant

import (
	"context"
	"net/http"
	"reflect"
	"slices"
	"sync"
	"sync/atomic"
	"testing"
	"time"

	"github.com/nwverse/persona/server/internal/db"
)

type countingBlockerQueueStore struct {
	*memBlockerQueueStore
	sweeps atomic.Int32
}

func newCountingBlockerQueueStore() *countingBlockerQueueStore {
	return &countingBlockerQueueStore{
		memBlockerQueueStore: newMemBlockerQueueStore(),
	}
}

func (c *countingBlockerQueueStore) TaskPlansQueued(ctx context.Context, now time.Time) ([]db.TaskPlanRow, error) {
	c.sweeps.Add(1)
	return c.memBlockerQueueStore.TaskPlansQueued(ctx, now)
}

func TestTodosV2BlockerDismissalSurvivesARepeatObservation(t *testing.T) {
	st := newMemBlockerStore()
	s, _ := newQuietServiceTimed(t, st, heldSuperviseTimings())
	setBlockersTodosV2Flag(t, s, true, false)
	ctx := t.Context()
	const repo = "github.com/example/repo"
	head := newMergeTrainTask(t, s, "Conflicting PR", "https://github.com/example/repo/pull/101")
	next := newMergeTrainTask(t, s, "Queued PR", "https://github.com/example/repo/pull/102")
	conflict := TodoPRStatus{State: "open", HeadOID: "sha-1", Conflicts: true}
	observeMergeTrainPR(t, s, head, conflict)
	observeMergeTrainPR(t, s, next, TodoPRStatus{State: "open"})
	blockerID := mergeTrainBlockerID(head.PRURL)

	w := doBlockerHTTP(s, http.MethodDelete, "/api/v1/todos/"+head.ID+"/blockers/"+blockerID, "full", "")
	if w.Code != http.StatusOK {
		t.Fatalf("DELETE merge_train blocker: status=%d body=%s", w.Code, w.Body.String())
	}
	observeMergeTrainPR(t, s, head, conflict)
	rows, err := st.ListTodoBlockersByTodo(ctx, head.ID)
	if err != nil || len(rows) != 1 || rows[0].State != db.TodoBlockerStateCancelled {
		t.Fatalf("repeat observations revived a dismissed conflict: %+v, %v", rows, err)
	}
	queue, _ := findRepoSnapshot(readMergeTrainSnapshot(t, s), repo)
	if queue.Head == nil || queue.Head.PRURL != next.PRURL || len(queue.Queue) != 0 {
		t.Fatalf("repeat observation restored a dismissed PR to the queue: %+v", queue)
	}
	g, ok := pendingMergeTrainTurn(s, next.ID)
	if !ok || g.MergeTrainTurn.PreviousState != "dismissed" || g.MergeTrainTurn.PreviousPRURL != head.PRURL {
		t.Fatalf("dismissal did not notify the promoted queue head: %+v", g)
	}
}

func TestTodosV2BlockerExternalPRCaseInsensitiveFastPath(t *testing.T) {
	cases := []struct {
		in   string
		want string
	}{
		{"HTTPS://GitHub.COM/Owner/Repo/pull/42/", "https://github.com/Owner/Repo/pull/42"},
		{"  http://GitLab.Example.COM:8443/Group/Proj/-/merge_requests/7/ ", "http://gitlab.example.com:8443/Group/Proj/-/merge_requests/7"},
		{"https://github.com/example/repo/pull/101", "https://github.com/example/repo/pull/101"},
		{"todo_abc", "todo_abc"},
		{"github.com/example/repo", "github.com/example/repo"},
		{"", ""},
	}
	for _, tc := range cases {
		if got := normalizeTodoBlockerPRRef(tc.in); got != tc.want {
			t.Errorf("normalizeTodoBlockerPRRef(%q) = %q, want %q", tc.in, got, tc.want)
		}
	}

	// Mixed-case external_pr URLs produce the same deterministic blocker ID and deduplicate on AddTodoBlocker.
	idMixed := todoBlockerID("todo_1", todoBlockerKindExternalPR, "https://github.com/Owner/Repo/pull/42")
	idLower := todoBlockerID("todo_1", todoBlockerKindExternalPR, "https://github.com/owner/repo/pull/42")
	idUpperHost := todoBlockerID("todo_1", todoBlockerKindExternalPR, "HTTPS://GitHub.COM/Owner/Repo/pull/42/")
	if idMixed != idLower || idMixed != idUpperHost {
		t.Fatalf("expected deterministic case-insensitive external_pr IDs, got mixed=%s lower=%s upperHost=%s", idMixed, idLower, idUpperHost)
	}

	st := newMemBlockerStore()
	s, _ := newQuietServiceOn(t, st)
	s.superviseTimes = superviseTimings{gather: time.Hour, every: time.Hour, urgent: time.Hour}
	setBlockersTodosV2Flag(t, s, true, false)

	ctx := context.Background()
	task, err := s.createTodo(ctx, "Downstream task", "Wait for mixed-case external PR", "conv1", "")
	if err != nil {
		t.Fatal(err)
	}

	// Simulate a legacy/historical mixed-case external_pr blocker row persisted in storage.
	legacyURL := "https://github.com/Owner/Repo/pull/42"
	if _, err := st.UpsertTodoBlocker(ctx, db.TodoBlockerRow{
		ID:        "blk_legacy_mixed",
		TodoID:    task.ID,
		Kind:      todoBlockerKindExternalPR,
		TargetRef: legacyURL,
		State:     db.TodoBlockerStateActive,
	}); err != nil {
		t.Fatal(err)
	}

	var mu sync.Mutex
	var unblocked []string
	s.setTodoBlockerUnblockedHook(func(_ context.Context, todoID string) {
		mu.Lock()
		unblocked = append(unblocked, todoID)
		mu.Unlock()
	})

	// Event-driven fast path arrives with lowercase PR URL.
	sum, err := s.reconcileTodoBlockersForPR(ctx, TodoPRStatus{
		URL:   "https://github.com/owner/repo/pull/42",
		State: "merged",
	})
	if err != nil {
		t.Fatalf("reconcileTodoBlockersForPR: %v", err)
	}
	if !reflect.DeepEqual(sum.ResolvedIDs, []string{"blk_legacy_mixed"}) {
		t.Fatalf("expected legacy mixed-case blocker to resolve, got %+v", sum)
	}
	if !reflect.DeepEqual(sum.UnblockedTodoIDs, []string{task.ID}) {
		t.Fatalf("expected task to unblock on fast path, got %+v", sum)
	}
	mu.Lock()
	gotHook := slices.Clone(unblocked)
	mu.Unlock()
	if !reflect.DeepEqual(gotHook, []string{task.ID}) {
		t.Fatalf("expected unblocked hook for %s, got %v", task.ID, gotHook)
	}
}

func TestTodosV2BlockerBatchUnblockDeduplicatesSweep(t *testing.T) {
	st := newCountingBlockerQueueStore()
	s, _ := newQuietServiceOn(t, st)
	s.superviseTimes = superviseTimings{gather: time.Hour, every: time.Hour, urgent: time.Hour}
	s.briefsOptional = true
	setBlockersTodosV2Flag(t, s, true, false)

	ctx := context.Background()
	sharedPR := "https://github.com/example/repo/pull/77"

	// Measure the exact number of TaskPlansQueued calls performed by one sweepAdmissionQueue pass.
	st.sweeps.Store(0)
	s.sweepAdmissionQueue(ctx)
	perSweep := st.sweeps.Load()
	if perSweep <= 0 {
		t.Fatalf("expected one sweepAdmissionQueue pass to query TaskPlansQueued, got %d", perSweep)
	}

	// Avoid shelling out to gh CLI during the open-PR observation below.
	s.setTodoBlockerPRFetcher(func(_ context.Context, _ string) (todoBlockerPRFact, bool) {
		return todoBlockerPRFact{}, false
	})

	var todoIDs []string
	for _, title := range []string{"Batch A", "Batch B", "Batch C"} {
		td, err := s.createTodo(ctx, title, "Blocked on shared PR", "conv1", "")
		if err != nil {
			t.Fatal(err)
		}
		todoIDs = append(todoIDs, td.ID)
		if _, err := s.AddTodoBlocker(ctx, td.ID, todoBlockerKindExternalPR, sharedPR, ""); err != nil {
			t.Fatal(err)
		}
	}
	slices.Sort(todoIDs)

	var mu sync.Mutex
	var hooked []string
	s.setTodoBlockerUnblockedHook(func(_ context.Context, todoID string) {
		mu.Lock()
		hooked = append(hooked, todoID)
		mu.Unlock()
	})

	// Open PR observation resolves nothing -> zero sweeps.
	st.sweeps.Store(0)
	openSum, err := s.reconcileTodoBlockersForPR(ctx, TodoPRStatus{URL: sharedPR, State: "open"})
	if err != nil {
		t.Fatalf("reconcile open PR: %v", err)
	}
	if len(openSum.UnblockedTodoIDs) != 0 || st.sweeps.Load() != 0 {
		t.Fatalf("expected 0 unblocked and 0 sweeps for open PR, got sum=%+v sweeps=%d", openSum, st.sweeps.Load())
	}

	// Merged PR observation unblocks all 3 to-dos in one pass -> 3 hooks fired, exactly 1 sweep.
	st.sweeps.Store(0)
	mergedSum, err := s.reconcileTodoBlockersForPR(ctx, TodoPRStatus{URL: sharedPR, State: "merged"})
	if err != nil {
		t.Fatalf("reconcile merged PR: %v", err)
	}
	if !reflect.DeepEqual(mergedSum.UnblockedTodoIDs, todoIDs) {
		t.Fatalf("UnblockedTodoIDs = %v, want %v", mergedSum.UnblockedTodoIDs, todoIDs)
	}
	mu.Lock()
	gotHooked := slices.Clone(hooked)
	mu.Unlock()
	slices.Sort(gotHooked)
	if !reflect.DeepEqual(gotHooked, todoIDs) {
		t.Fatalf("unblocked hooks = %v, want %v", gotHooked, todoIDs)
	}
	if gotSweeps := st.sweeps.Load(); gotSweeps != perSweep {
		t.Fatalf("expected exactly 1 admission queue sweep (%d queries) for batch unblock of %d todos, got %d",
			perSweep, len(todoIDs), gotSweeps)
	}

	// Single-item DELETE cancellation still triggers an immediate admission queue sweep once upon unblock.
	singleTodo, err := s.createTodo(ctx, "Single delete unblock", "Blocked on PR", "conv1", "")
	if err != nil {
		t.Fatal(err)
	}
	row, err := s.AddTodoBlocker(ctx, singleTodo.ID, todoBlockerKindExternalPR, "https://github.com/example/repo/pull/88", "")
	if err != nil || row == nil {
		t.Fatalf("AddTodoBlocker: row=%+v err=%v", row, err)
	}
	st.sweeps.Store(0)
	w := doBlockerHTTP(s, http.MethodDelete, "/api/v1/todos/"+singleTodo.ID+"/blockers/"+row.ID, "full", "")
	if w.Code != http.StatusOK {
		t.Fatalf("DELETE single blocker: status=%d body=%s", w.Code, w.Body.String())
	}
	if gotSweeps := st.sweeps.Load(); gotSweeps != perSweep {
		t.Fatalf("expected 1 immediate sweep (%d queries) on single DELETE unblock, got %d", perSweep, gotSweeps)
	}
}

func TestTodosV2BlockerConsistencyFlagOffNoSideEffects(t *testing.T) {
	st := newCountingBlockerQueueStore()
	f := newFakeHub().withMachine()
	s := newServiceOn(t, f, st)
	s.superviseTimes = superviseTimings{gather: time.Hour, every: time.Hour, urgent: time.Hour}
	s.briefsOptional = true

	ctx := context.Background()
	if s.settings(ctx).todosV2On() {
		t.Fatal("expected todos_v2 default false")
	}
	td, err := s.createTodo(ctx, "Flag off task", "No side effects", "conv1", "")
	if err != nil {
		t.Fatal(err)
	}

	w := doBlockerHTTP(s, http.MethodDelete, "/api/v1/todos/"+td.ID+"/blockers/blk_any", "full", "")
	if w.Code != http.StatusConflict {
		t.Fatalf("expected 409 when todos_v2=false, got %d body=%s", w.Code, w.Body.String())
	}
	sum, err := s.reconcileTodoBlockersForPR(ctx, TodoPRStatus{
		URL:   "https://github.com/example/repo/pull/42",
		State: "merged",
	})
	if err != nil || sum.Evaluated != 0 || len(sum.UnblockedTodoIDs) != 0 {
		t.Fatalf("expected zero-op reconcile when todos_v2=false, got sum=%+v err=%v", sum, err)
	}
	if got := st.sweeps.Load(); got != 0 {
		t.Fatalf("expected 0 sweeps when todos_v2=false, got %d", got)
	}
}
