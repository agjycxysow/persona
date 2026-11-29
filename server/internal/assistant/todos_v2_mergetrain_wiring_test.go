package assistant

import (
	"context"
	"encoding/json"
	"net/http"
	"testing"
	"time"

	"github.com/nwverse/persona/server/internal/assistant/todo/mergetrain"
)

func setMergeTrainTodosV2Flag(t *testing.T, s *Service, want, expected bool) {
	t.Helper()
	body, err := json.Marshal(map[string]any{"todos_v2": want, "expected_todos_v2": expected})
	if err != nil {
		t.Fatal(err)
	}
	w, _ := permissionSettingsRequest(t, s, "PUT", "/api/v1/assistant", s.managerIdentity(), "full", string(body))
	if w.Code != http.StatusOK {
		t.Fatalf("PUT todos_v2=%v: code=%d body=%s", want, w.Code, w.Body.String())
	}
}

func newMergeTrainTask(t *testing.T, s *Service, title, prURL string) Todo {
	t.Helper()
	ctx := context.Background()
	task, err := s.createTodo(ctx, title, "Track merge train PR status.", "conv1", "")
	if err != nil {
		t.Fatal(err)
	}
	s.superviseTodo(ctx, task.ID, "conv1", []string{"The PR is merged."}, 0)
	s.setTaskStage(ctx, task.ID, "review", prURL)
	return todoNow(s, task.ID)
}

func findRepoSnapshot(snap mergetrain.Snapshot, repoKey string) (mergetrain.RepoSnapshot, bool) {
	for _, r := range snap.Repos {
		if r.RepoKey == repoKey {
			return r, true
		}
	}
	return mergetrain.RepoSnapshot{}, false
}

func readMergeTrainSnapshot(t *testing.T, s *Service) mergetrain.Snapshot {
	t.Helper()
	snap, _, err := s.readMergeTrain(t.Context())
	if err != nil {
		t.Fatal(err)
	}
	return snap
}

func observeMergeTrainPR(t *testing.T, s *Service, task Todo, status TodoPRStatus) {
	t.Helper()
	if status.URL == "" {
		status.URL = task.PRURL
	}
	if status.CheckedAt.IsZero() {
		status.CheckedAt = time.Now()
	}
	if err := s.applyPRStatus(t.Context(), task, status); err != nil {
		t.Fatal(err)
	}
}

func TestTodosV2MergeTrainOffBypassAndRestore(t *testing.T) {
	s, _ := newQuietServiceTimed(t, newMemBlockerStore(), heldSuperviseTimings())
	task := newMergeTrainTask(t, s, "Conflicting PR", "https://github.com/example/repo/pull/10")
	open := TodoPRStatus{State: "open", HeadOID: "head-one", Conflicts: true}
	observeMergeTrainPR(t, s, task, open)
	if snap := readMergeTrainSnapshot(t, s); len(snap.Repos) != 0 {
		t.Fatalf("queue visible with Labs off: %+v", snap.Repos)
	}
	setMergeTrainTodosV2Flag(t, s, true, false)
	observeMergeTrainPR(t, s, task, open)
	first, ok := readMergeTrainSnapshot(t, s).Head("github.com/example/repo")
	if !ok || first.TodoID != task.ID {
		t.Fatalf("expected active conflict at the head: %+v", first)
	}
	setMergeTrainTodosV2Flag(t, s, false, true)
	if snap := readMergeTrainSnapshot(t, s); len(snap.Repos) != 0 {
		t.Fatalf("rollback left the queue visible: %+v", snap.Repos)
	}
	setMergeTrainTodosV2Flag(t, s, true, false)
	if head, ok := readMergeTrainSnapshot(t, s).Head("github.com/example/repo"); !ok || head != first {
		t.Fatalf("re-enabling Labs changed saved membership: got %+v, want %+v", head, first)
	}
}

func TestTodosV2MergeTrainSiblingPRGetsItsOwnTurnWake(t *testing.T) {
	s, _ := newQuietServiceTimed(t, newMemBlockerStore(), heldSuperviseTimings())
	setMergeTrainTodosV2Flag(t, s, true, false)
	const first, second = "https://github.com/example/repo/pull/15", "https://github.com/example/repo/pull/16"
	task := newMergeTrainTask(t, s, "Two PRs for one task", first)
	observeMergeTrainPR(t, s, task, TodoPRStatus{URL: first, State: "open"})
	s.setTaskStage(t.Context(), task.ID, "review", second)
	observeMergeTrainPR(t, s, task, TodoPRStatus{URL: second, State: "open"})
	snap := buildMergeTrainSnapshotResponse(readMergeTrainSnapshot(t, s), nil)
	if b := snap.ByTodo[task.ID]; b.Position != 1 {
		t.Fatalf("sibling PR overwrote the head badge: %+v", b)
	}
	observeMergeTrainPR(t, s, task, TodoPRStatus{URL: first, State: "merged"})
	sig, ok := pendingMergeTrainTurn(s, task.ID)
	if !ok || sig.PRURL != second {
		t.Fatalf("second PR did not get its own turn wake: %+v", sig)
	}
	if _, valid, err := s.mergeTrainHeadForWake(t.Context(), sig); err != nil || !valid {
		t.Fatalf("turn wake could not be revalidated: %+v, %v", sig, err)
	}
}
