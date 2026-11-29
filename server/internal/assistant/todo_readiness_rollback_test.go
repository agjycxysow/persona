package assistant

import (
	"encoding/json"
	"testing"
	"time"
)

func TestTodoExplicitStageWaitSurvivesLabsRollbackPostgres(t *testing.T) {
	ctx := t.Context()
	st := todoTestDB(t)
	s, _ := newQuietServiceTimed(t, st, heldSuperviseTimings())
	s.briefsOptional = true
	setBlockersTodosV2Flag(t, s, true, false)
	root := createRequestAndPiece(t, s, "", "Rollout", "", "", nil)
	prereq := createRequestAndPiece(t, s, "", "Implementation", "", root.ID, nil)
	const waitPR = "https://github.com/example/app/pull/104"
	args, _ := json.Marshal(map[string]any{
		"title": "Publish", "part_of": root.ID, "after": []string{prereq.ID}, "unlock_stage": "pr_open",
		"blocked_by_pr": []string{waitPR},
	})
	if _, err := s.toolTodoCreate(ctx, "server", "conv1", args); err != nil {
		t.Fatal(err)
	}
	item := findTodoByTitleForTest(s, "Publish")
	planArgs, _ := json.Marshal(map[string]any{"tasks": []map[string]any{{
		"todo_id": item.ID, "title": item.Title, "prompt": "Publish the build",
		"role": "worker", "readonly": true, "machine": "server", "cwd": "/work/app",
	}}})
	if _, err := s.toolTaskPlanFrom(ctx, "server", "conv1", planArgs); err != nil {
		t.Fatal(err)
	}
	plans, err := s.conversationPlans(ctx, "conv1")
	if err != nil || len(plans) != 1 {
		t.Fatalf("expected the saved plan, got %v, err=%v", plans, err)
	}
	plan := plans[0]
	if plan.State != planStarted {
		plan, err = s.startPlan(ownerStart(ctx), plan.ID, nil, false)
		if err != nil {
			t.Fatal(err)
		}
	}
	if task := plan.Tasks[0]; task.Error != "" || task.TodoID != item.ID || task.Queue == nil {
		t.Fatalf("expected the approved start to wait on the existing bindings, got %+v", task)
	}
	setBlockersTodosV2Flag(t, s, false, true)
	restarted, f := newQuietServiceTimed(t, st, heldSuperviseTimings())
	restarted.briefsOptional = true
	if err := restarted.ensureTodosLoaded(ctx); err != nil {
		t.Fatal(err)
	}
	persisted, err := restarted.loadPlan(ctx, plan.ID)
	if err != nil {
		t.Fatal(err)
	}
	task := persisted.Tasks[0]
	if sum, err := restarted.reconcileTodoBlockersForPR(ctx, TodoPRStatus{URL: waitPR, State: "merged", CheckedAt: time.Now()}); err != nil || len(sum.ResolvedIDs) != 1 {
		t.Fatalf("approved PR wait did not reconcile with Labs off: %+v, err=%v", sum, err)
	}
	if err := restarted.checkTodoStartReadiness(ctx, task); err == nil || len(f.started()) != 0 {
		t.Fatal("clearing the PR wait released the still-unsatisfied stage requirement")
	}
	const pr = "https://github.com/example/app/pull/103"
	restarted.setTaskStage(ctx, prereq.ID, "review", pr)
	if err := restarted.checkTodoStartReadiness(ctx, task); err != nil {
		t.Fatalf("the explicit stage requirement was satisfied with Labs off: %v", err)
	}
	if sum, err := restarted.ReconcileTodoBlockers(ctx, prereq.ID); err != nil || len(sum.ResolvedIDs) != 1 {
		t.Fatalf("expected the stage mirror to clear with Labs off: %+v, err=%v", sum, err)
	}
	waitForCondition(t, 3*time.Second, "approved start after both persisted waits clear", func() bool { return len(f.started()) == 1 })
}
