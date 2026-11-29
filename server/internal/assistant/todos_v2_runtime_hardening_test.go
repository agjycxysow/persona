package assistant

import (
	"context"
	"net/http"
	"strings"
	"testing"
	"time"

	"github.com/nwverse/persona/server/internal/db"
)

func TestTodosV2LegacyMergeTrainRowsRemainAdvisoryAfterRestart(t *testing.T) {
	st := todoTestDB(t)
	ctx := t.Context()
	first, _ := newQuietServiceTimed(t, st, heldSuperviseTimings())
	setMergeTrainTodosV2Flag(t, first, true, false)
	const repo = "github.com/example/hardening-repo"
	const pr = "https://github.com/example/hardening-repo/pull/101"
	task := newMergeTrainTask(t, first, "Persistent PR facts", pr)
	legacy, err := st.UpsertTodoBlocker(ctx, db.TodoBlockerRow{
		ID: "mt_legacy", TodoID: task.ID, Kind: todoBlockerKindMergeTrain, TargetRef: repo, Attempts: 2,
		ConditionJSON: `{"repo_key":"github.com/example/hardening-repo","last_head_oid":"old-head"}`,
	})
	if err != nil || legacy == nil {
		t.Fatalf("seed legacy blocker: %+v, %v", legacy, err)
	}
	observeMergeTrainPR(t, first, task, TodoPRStatus{State: "open", HeadOID: "new-head", Conflicts: true})
	setMergeTrainTodosV2Flag(t, first, false, true)
	first.stopSuperviseTimers()
	restarted := newRestartedMergeTrainService(t, st)
	if w := getMergeTrainHTTP(t, restarted, "full"); w.Code != http.StatusConflict {
		t.Fatalf("GET with Labs off after restart = %d", w.Code)
	}
	setMergeTrainTodosV2Flag(t, restarted, true, false)
	if obs, ok := readMergeTrainSnapshot(t, restarted).Head(repo); !ok || obs.TodoID != task.ID || !obs.Conflicts || obs.HeadOID != "new-head" {
		t.Fatalf("lost PR facts across rollback: %+v", obs)
	}
	task = todoNow(restarted, task.ID)
	if r, err := restarted.taskTodoReadiness(ctx, task, PlanTask{}); err != nil || !r.ready() {
		t.Fatalf("legacy merge train row affected readiness: %+v, %v", r, err)
	}
	observeMergeTrainPR(t, restarted, task, TodoPRStatus{State: "open", HeadOID: "clear-head"})
	observeMergeTrainPR(t, restarted, task, TodoPRStatus{State: "merged", HeadOID: "clear-head"})
	if _, err := restarted.ReconcileTodoBlockers(ctx, ""); err != nil {
		t.Fatal(err)
	}
	rows, err := st.ListTodoBlockersByTodo(ctx, task.ID)
	if err != nil || len(rows) != 1 || rows[0].ID != legacy.ID || rows[0].State != legacy.State ||
		rows[0].Attempts != legacy.Attempts || rows[0].ConditionJSON != legacy.ConditionJSON || !rows[0].UpdatedAt.Equal(legacy.UpdatedAt) {
		t.Fatalf("observations rewrote a legacy blocker: %+v, %v", rows, err)
	}
}

func TestTodoLegacyMergeTrainReceiptCannotShadowExplicitBlockerWake(t *testing.T) {
	st := todoTestDB(t)
	s, _ := newQuietServiceTimed(t, st, heldSuperviseTimings())
	ctx := t.Context()
	setTodosV2Enabled(t, s, true)
	task := newMergeTrainTask(t, s, "PR dependency", "https://github.com/example/app/pull/5")
	explicit, err := s.AddTodoBlocker(ctx, task.ID, todoBlockerKindExternalPR, "https://github.com/example/app/pull/6", "")
	if err != nil || explicit == nil {
		t.Fatalf("bind external PR: %+v, %v", explicit, err)
	}
	legacy, err := st.UpsertTodoBlocker(ctx, db.TodoBlockerRow{
		ID: "mt_older", TodoID: task.ID, Kind: todoBlockerKindMergeTrain, TargetRef: task.PRURL,
	})
	if err != nil || legacy == nil {
		t.Fatalf("seed merge train blocker: %+v, %v", legacy, err)
	}
	at := time.Now().UTC()
	for i, id := range []string{explicit.ID, legacy.ID} {
		if row, err := st.FinishTodoBlockerWithWake(ctx, id, nil, false, at.Add(time.Duration(i)*time.Second)); err != nil || row == nil {
			t.Fatalf("seed receipt for %s: %+v, %v", id, row, err)
		}
	}
	if _, err := s.ReconcileTodoBlockers(ctx, ""); err != nil {
		t.Fatal(err)
	}
	s.supervise.mu.Lock()
	wake := s.supervise.pending[task.ID+"|"+sigBlockersUnblocked]
	s.supervise.mu.Unlock()
	if !strings.HasPrefix(wake.Key, explicit.ID+"@") {
		t.Fatalf("explicit wait did not emit a wake: %+v", wake)
	}
}

func newRestartedMergeTrainService(t *testing.T, st Store) *Service {
	t.Helper()
	f := newFakeHub()
	f.inbox = newFakeInbox()
	f.sessions["box"] = nil
	f.hello.Assistant.MachineID = "server"
	f.known["conv1"] = true
	// Leave f.settings == nil so the restarted Service loads persisted Settings (including todos_v2=true) from st.
	s := newServiceOn(t, f, st)
	t.Cleanup(s.stopQuietTimers)
	s.stopSuperviseTimers()
	s.superviseTimes = superviseTimings{gather: time.Hour, every: time.Hour, urgent: time.Hour}
	return s
}

func TestTodosV2RuntimeHardeningBypassWhenFlagOff(t *testing.T) {
	ctx := context.Background()
	store := newMemBlockerStore()
	s, _ := newQuietServiceOn(t, store)
	s.superviseTimes = superviseTimings{gather: time.Hour, every: time.Hour, urgent: time.Hour}
	if s.settings(ctx).todosV2On() {
		t.Fatal("expected todos_v2 default false")
	}

	prURL := "https://github.com/example/off-repo/pull/55"
	task := newMergeTrainTask(t, s, "Off flag task", prURL)
	_ = s.linkTodoAgent(ctx, task.ID, "box", "sess-off", "Off flag task", "/code/app", "claude")
	task = todoNow(s, task.ID)

	// Merge-train conflicts under todos_v2=false must write zero rows to todo_blockers.
	now := time.Now().UTC()
	for i, head := range []string{"off-1", "off-2"} {
		if err := s.applyPRStatus(ctx, task, TodoPRStatus{
			URL:       prURL,
			State:     "open",
			HeadOID:   head,
			Review:    "approved",
			Checks:    "failure",
			Conflicts: true,
			CheckedAt: now.Add(time.Duration(i) * time.Second),
		}); err != nil {
			t.Fatal(err)
		}
	}
	rows, err := store.ListTodoBlockersByTodo(ctx, task.ID)
	if err != nil {
		t.Fatal(err)
	}
	if len(rows) != 0 {
		t.Fatalf("todos_v2=false wrote todo_blockers rows: %+v", rows)
	}
}
