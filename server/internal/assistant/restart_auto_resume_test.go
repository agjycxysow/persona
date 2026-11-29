package assistant

import (
	"context"
	"encoding/json"
	"errors"
	"net/http"
	"strings"
	"testing"
	"time"

	"github.com/nwverse/persona/server/internal/db"
	"github.com/nwverse/persona/server/internal/proto"
)

func TestRestartRecoveryTargetsCheckpointAndPreservesSibling(t *testing.T) {
	for _, mode := range []string{"startup", "auto-resume"} {
		t.Run(mode, func(t *testing.T) {
			s, f, task, now := restartAutoResumeFixture(t, mode == "auto-resume")
			ctx := context.Background()
			setRestartRecoveryTodosV2(t, s, true, false)
			const siblingMachine = "other"
			const sessionID = "s-auto"
			if err := s.linkTodoAgentWithSource(ctx, task.ID, siblingMachine, sessionID, "Sibling Agent", "/tmp/work", "claude", "", "assistant", ""); err != nil {
				t.Fatal(err)
			}
			f.mu.Lock()
			f.sessions["mac"][0].Status = proto.StatusIdle
			f.sessions["mac"][0].Capabilities.Send = true
			f.sessions[siblingMachine] = []proto.Session{{
				MachineID: siblingMachine, SessionID: sessionID, Status: proto.StatusWorking, State: proto.StateWorking,
			}}
			f.devices = append(f.devices, Device{ID: siblingMachine, Online: true, Reachable: true})
			sessions := []proto.Session{f.sessions["mac"][0], f.sessions[siblingMachine][0]}
			f.mu.Unlock()
			for _, session := range sessions {
				if err := s.RecordSupervisedTaskActive(ctx, task.ID, session.MachineID, session.SessionID, "boot-previous"); err != nil {
					t.Fatal(err)
				}
			}
			records, err := s.todoRecoveryStore().ListTodoRecoveryStates(ctx)
			if err != nil || len(records) != 2 {
				t.Errorf("expected one checkpoint per linked Agent, got %+v, err=%v", records, err)
			}
			sweep := func() []string {
				if mode == "auto-resume" {
					return s.runRestartAutoResumeSweep(ctx, now, machineSessions{}).RecoveredTodoIDs
				}
				result, _ := s.RunRestartRecoverySweep(ctx, "boot-current", sessions)
				return result.RecoveredTodoIDs
			}

			var targets [][2]string
			f.answerNode(DeviceSessionSend, func(machine string, raw json.RawMessage) (any, error) {
				var p struct {
					SessionID string `json:"session_id"`
				}
				if err := json.Unmarshal(raw, &p); err != nil {
					return nil, err
				}
				targets = append(targets, [2]string{machine, p.SessionID})
				if len(targets) == 1 {
					return nil, errors.New("device refused the message")
				}
				return map[string]any{"ok": true}, nil
			})
			if got := sweep(); len(got) != 0 {
				t.Errorf("refused send reported as recovered: %v", got)
			}
			if got := sweep(); len(got) != 1 || got[0] != task.ID {
				t.Errorf("retry after a refused send did not recover the target: %v", got)
			}
			if got := sweep(); len(got) != 0 {
				t.Errorf("replayed an accepted recovery: %v", got)
			}
			want := [2]string{"mac", sessionID}
			if len(targets) != 2 || targets[0] != want || targets[1] != want {
				t.Errorf("attempted %v, want two sends to %v only", targets, want)
			}
			records, err = s.todoRecoveryStore().ListTodoRecoveryStates(ctx)
			if err != nil || len(records) != 2 {
				t.Fatalf("expected both checkpoints after recovery, got %+v, err=%v", records, err)
			}
			for _, record := range records {
				wantAttempts := 0
				if record.MachineID == "mac" {
					wantAttempts = 1
				}
				if record.RecoveryAttempts != wantAttempts {
					t.Errorf("checkpoint %s/%s has %d attempts, want %d", record.MachineID, record.SessionID, record.RecoveryAttempts, wantAttempts)
				}
			}
		})
	}
}

func TestRestartAutoResumeDoesNotReplayAnUnconfirmedSend(t *testing.T) {
	s, f, task, now := restartAutoResumeFixture(t, true)
	ctx := context.Background()
	seedRestartAutoResumeState(t, s, task, "boot-previous", 0, nil)
	f.answerNode(DeviceSessionStart, func(string, json.RawMessage) (any, error) {
		return nil, context.DeadlineExceeded
	})
	s.runRestartAutoResumeSweep(ctx, now, machineSessions{})
	s.runRestartAutoResumeSweep(ctx, now.Add(2*time.Hour), machineSessions{})
	starts := startCalls(f)
	if len(starts) != 1 || starts[0]["resume_session_id"] != "s-auto" {
		t.Fatalf("expected one resume of the checkpointed session after an unconfirmed send: %v", starts)
	}
}

func TestRestartAutoResumeSettingDefaultsOffAndPersists(t *testing.T) {
	s, _ := newQuietServiceOn(t, nil)
	ctx := context.Background()
	if s.settings(ctx).restartAutoResumeOn() {
		t.Fatal("restart auto-resume is on by default")
	}
	body, err := json.Marshal(map[string]bool{"restart_auto_resume": true})
	if err != nil {
		t.Fatal(err)
	}
	w, _ := permissionSettingsRequest(t, s, http.MethodPut, "/api/v1/assistant", s.managerIdentity(), "full", string(body))
	if w.Code != http.StatusOK {
		t.Fatalf("PUT restart_auto_resume: code=%d body=%s", w.Code, w.Body.String())
	}
	if !s.settings(ctx).restartAutoResumeOn() {
		t.Fatal("restart_auto_resume did not persist")
	}
}

func setRestartAutoResume(t *testing.T, s *Service, on bool) {
	t.Helper()
	setSettings(t, s, func(v *Settings) { v.RestartAutoResume = &on })
}

func restartAutoResumeFixture(t *testing.T, autoResume bool) (*Service, *fakeHub, Todo, time.Time) {
	t.Helper()
	s, f := newQuietServiceOn(t, nil)
	s.superviseTimes = superviseTimings{gather: time.Hour, every: time.Hour, urgent: time.Hour}
	task := setupSupervisedRecoveryTask(t, s, f, "Restart auto-resume task", "s-auto", "assistant", []string{"All checks pass."})
	// Cap escalation uses the sweep time for its gather window. Keep that window
	// open so the test can inspect the pending signal before it is delivered.
	now := time.Now().UTC()
	f.mu.Lock()
	known := false
	for i := range f.devices {
		if f.devices[i].ID == "mac" {
			f.devices[i].Online, f.devices[i].Reachable = true, true
			known = true
		}
	}
	if !known {
		f.devices = append(f.devices, Device{ID: "mac", Name: "Mac", Online: true, Reachable: true})
	}
	for i := range f.sessions["mac"] {
		if f.sessions["mac"][i].SessionID == "s-auto" {
			f.sessions["mac"][i].Status = proto.StatusInterrupted
			f.sessions["mac"][i].Capabilities = &proto.SessionCapabilities{Read: true, StopCause: proto.StopRestart}
			f.sessions["mac"][i].UpdatedAt = now.Add(-time.Minute)
		}
	}
	f.mu.Unlock()
	resumingNode(f)
	setRestartAutoResume(t, s, autoResume)
	s.setBootEpoch("boot-current")
	return s, f, task, now
}

func seedRestartAutoResumeState(
	t *testing.T,
	s *Service,
	task Todo,
	boot string,
	attempts int,
	lastRecovered *time.Time,
) {
	t.Helper()
	if err := s.todoRecoveryStore().RecordTodoActiveCheckpoint(context.Background(), db.TodoRecoveryState{
		TodoID:              task.ID,
		MachineID:           "mac",
		SessionID:           "s-auto",
		LastActiveBootEpoch: boot,
		RecoveryAttempts:    attempts,
		LastRecoveredAt:     lastRecovered,
		UpdatedAt:           time.Date(2026, 11, 29, 1, 0, 0, 0, time.UTC),
	}); err != nil {
		t.Fatal(err)
	}
}

func restartAutoResumePrompts(f *fakeHub) []string {
	var prompts []string
	for _, call := range startCalls(f) {
		if prompt, _ := call["prompt"].(string); prompt != "" {
			prompts = append(prompts, prompt)
		}
	}
	return append(prompts, sentToAgent(f)...)
}

func setRestartAutoResumeSession(t *testing.T, s *Service, f *fakeHub, status string, cause proto.StopCause, online bool) {
	t.Helper()
	f.mu.Lock()
	defer f.mu.Unlock()
	for i := range f.devices {
		if f.devices[i].ID == "mac" {
			f.devices[i].Online, f.devices[i].Reachable = online, online
		}
	}
	for i := range f.sessions["mac"] {
		if f.sessions["mac"][i].SessionID == "s-auto" {
			f.sessions["mac"][i].Status = status
			f.sessions["mac"][i].Capabilities = &proto.SessionCapabilities{Read: true, StopCause: cause}
		}
	}
}

func TestRestartAutoResumeIsOptInAndServerRestartIsIdempotent(t *testing.T) {
	s, f, task, now := restartAutoResumeFixture(t, false)
	ctx := context.Background()
	seedRestartAutoResumeState(t, s, task, "boot-previous", 0, nil)

	first := s.runRestartAutoResumeSweep(ctx, now, machineSessions{})
	if len(first.RecoveredTodoIDs) != 0 || len(restartAutoResumePrompts(f)) != 0 {
		t.Fatalf("default-off sweep resumed work: result=%+v prompts=%v", first, restartAutoResumePrompts(f))
	}

	setRestartAutoResume(t, s, true)
	first = s.runRestartAutoResumeSweep(ctx, now, machineSessions{})
	prompts := restartAutoResumePrompts(f)
	if len(first.RecoveredTodoIDs) != 1 || first.RecoveredTodoIDs[0] != task.ID || len(prompts) != 1 {
		t.Fatalf("server restart was not resumed once: result=%+v prompts=%v", first, prompts)
	}
	if sent := prompts[0]; !strings.Contains(sent, "attempt 1/2") || !strings.Contains(sent, "restart interrupted") {
		t.Fatalf("resume prompt = %q", sent)
	}
	state, found, err := s.todoRecoveryStore().GetTodoRecoveryState(ctx, task.ID)
	if err != nil || !found || state.RecoveryAttempts != 1 || state.LastActiveBootEpoch != "boot-current" || state.LastRecoveredAt == nil {
		t.Fatalf("recovery state after resume = %+v found=%t err=%v", state, found, err)
	}

	second := s.runRestartAutoResumeSweep(ctx, now, machineSessions{})
	if len(second.RecoveredTodoIDs) != 0 || len(restartAutoResumePrompts(f)) != 1 {
		t.Fatalf("duplicate server-restart sweep sent again: result=%+v prompts=%v", second, restartAutoResumePrompts(f))
	}
}

func TestRestartAutoResumeNodeRestartAndAttemptCap(t *testing.T) {
	s, f, task, now := restartAutoResumeFixture(t, true)
	ctx := context.Background()
	setRestartAutoResumeSession(t, s, f, proto.StatusIdle, proto.StopRestart, true)
	seedRestartAutoResumeState(t, s, task, "boot-current", 0, nil)

	first := s.runRestartAutoResumeSweep(ctx, now, machineSessions{})
	prompts := restartAutoResumePrompts(f)
	if len(first.RecoveredTodoIDs) != 1 || len(prompts) != 1 {
		t.Fatalf("node restart was not resumed: result=%+v prompts=%v", first, prompts)
	}
	if sent := prompts[0]; !strings.Contains(sent, "attempt 1/2") {
		t.Fatalf("first prompt = %q", sent)
	}

	second := s.runRestartAutoResumeSweep(ctx, now, machineSessions{})
	if len(second.RecoveredTodoIDs) != 0 || len(restartAutoResumePrompts(f)) != 1 {
		t.Fatalf("same node restart was resumed twice: result=%+v prompts=%v", second, restartAutoResumePrompts(f))
	}

	now2 := now.Add(2 * time.Hour)
	f.mu.Lock()
	for i := range f.sessions["mac"] {
		if f.sessions["mac"][i].SessionID == "s-auto" {
			f.sessions["mac"][i].UpdatedAt = now2.Add(-time.Minute)
		}
	}
	f.mu.Unlock()
	second = s.runRestartAutoResumeSweep(ctx, now2, machineSessions{})
	prompts = restartAutoResumePrompts(f)
	if len(second.RecoveredTodoIDs) != 1 || len(prompts) != 2 || !strings.Contains(prompts[1], "attempt 2/2") {
		t.Fatalf("second node restart did not resume: result=%+v prompts=%v", second, prompts)
	}

	now3 := now2.Add(2 * time.Hour)
	f.mu.Lock()
	for i := range f.sessions["mac"] {
		if f.sessions["mac"][i].SessionID == "s-auto" {
			f.sessions["mac"][i].UpdatedAt = now3.Add(-time.Minute)
		}
	}
	f.mu.Unlock()
	third := s.runRestartAutoResumeSweep(ctx, now3, machineSessions{})
	if len(third.EscalatedTodoIDs) != 1 || third.EscalatedTodoIDs[0] != task.ID || len(restartAutoResumePrompts(f)) != 2 {
		t.Fatalf("attempt cap did not escalate without another send: result=%+v prompts=%v", third, restartAutoResumePrompts(f))
	}
	s.supervise.mu.Lock()
	sig, found := s.supervise.pending[task.ID+"|"+sigRecovered]
	s.supervise.mu.Unlock()
	if !found || !strings.Contains(sig.Detail, "2-attempt cap") {
		t.Fatalf("cap escalation signal = %+v found=%t", sig, found)
	}
}

func TestRestartAutoResumeCooldown(t *testing.T) {
	s, f, task, now := restartAutoResumeFixture(t, true)
	ctx := context.Background()
	last := now.Add(-30 * time.Minute)
	seedRestartAutoResumeState(t, s, task, "boot-previous", 1, &last)

	skipped := s.runRestartAutoResumeSweep(ctx, now, machineSessions{})
	if len(skipped.RecoveredTodoIDs) != 0 || len(restartAutoResumePrompts(f)) != 0 || len(skipped.Audit) != 1 || skipped.Audit[0].Reason != "cooldown" {
		t.Fatalf("cooldown sweep = %+v prompts=%v", skipped, restartAutoResumePrompts(f))
	}

	later := now.Add(31 * time.Minute)
	resumed := s.runRestartAutoResumeSweep(ctx, later, machineSessions{})
	if len(resumed.RecoveredTodoIDs) != 1 || len(restartAutoResumePrompts(f)) != 1 {
		t.Fatalf("resume after cooldown = %+v prompts=%v", resumed, restartAutoResumePrompts(f))
	}
}

func TestRestartAutoResumeRefusesUnsafeStates(t *testing.T) {
	for _, tc := range []struct {
		name   string
		setup  func(context.Context, *Service, *fakeHub, Todo, time.Time)
		reason string
	}{
		{
			name: "pending review",
			setup: func(ctx context.Context, s *Service, _ *fakeHub, task Todo, now time.Time) {
				s.updateSupervision(ctx, task.ID, func(v *Supervision) bool {
					v.State, v.PendingSince = reviewPending, &now
					return true
				})
			},
			reason: "review_or_parked",
		},
		{
			name: "needs user",
			setup: func(ctx context.Context, s *Service, _ *fakeHub, task Todo, _ time.Time) {
				s.updateSupervision(ctx, task.ID, func(v *Supervision) bool {
					v.State = reviewNeedsUser
					return true
				})
			},
			reason: "review_or_parked",
		},
		{
			name: "parked",
			setup: func(ctx context.Context, s *Service, _ *fakeHub, task Todo, _ time.Time) {
				s.updateSupervision(ctx, task.ID, func(v *Supervision) bool {
					v.State = reviewParked
					return true
				})
			},
			reason: "review_or_parked",
		},
		{
			name: "user stopped",
			setup: func(_ context.Context, _ *Service, f *fakeHub, _ Todo, _ time.Time) {
				setRestartAutoResumeSession(t, nil, f, proto.StatusIdle, proto.StopUser, true)
			},
			reason: "not_restart_interrupted",
		},
		{
			name: "offline",
			setup: func(_ context.Context, _ *Service, f *fakeHub, _ Todo, _ time.Time) {
				setRestartAutoResumeSession(t, nil, f, proto.StatusInterrupted, proto.StopRestart, false)
			},
			reason: "machine_offline",
		},
		{
			name: "still working",
			setup: func(_ context.Context, _ *Service, f *fakeHub, _ Todo, _ time.Time) {
				setRestartAutoResumeSession(t, nil, f, proto.StatusWorking, proto.StopRestart, true)
			},
			reason: "not_restart_interrupted",
		},
	} {
		t.Run(tc.name, func(t *testing.T) {
			s, f, task, now := restartAutoResumeFixture(t, true)
			ctx := context.Background()
			seedRestartAutoResumeState(t, s, task, "boot-previous", 0, nil)
			tc.setup(ctx, s, f, task, now)
			res := s.runRestartAutoResumeSweep(ctx, now, machineSessions{})
			if len(res.RecoveredTodoIDs) != 0 || len(restartAutoResumePrompts(f)) != 0 {
				t.Fatalf("unsafe state resumed: result=%+v prompts=%v", res, restartAutoResumePrompts(f))
			}
			if len(res.SkippedTodoIDs) != 1 || res.SkippedTodoIDs[0] != task.ID || len(res.Audit) != 1 || res.Audit[0].Reason != tc.reason {
				t.Fatalf("unsafe-state audit = %+v, want reason %s", res, tc.reason)
			}
		})
	}
}
