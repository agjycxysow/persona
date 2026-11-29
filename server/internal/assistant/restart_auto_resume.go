package assistant

import (
	"context"
	"fmt"
	"strings"
	"time"

	"github.com/nwverse/persona/server/internal/db"
	"github.com/nwverse/persona/server/internal/proto"
	"github.com/nwverse/persona/server/internal/rpc"
)

const (
	maxRestartAutoResumeAttempts = 2
	restartAutoResumeCooldown    = time.Hour
)

type restartAutoResumeAudit struct {
	TodoID    string
	MachineID string
	SessionID string
	Action    string
	Reason    string
	Attempt   int
	At        time.Time
}

type restartAutoResumeResult struct {
	RecoveredTodoIDs []string
	EscalatedTodoIDs []string
	SkippedTodoIDs   []string
	Audit            []restartAutoResumeAudit
}

func (s *Service) supervisedTaskRecoveryEnabled(ctx context.Context) bool {
	cfg := s.settings(ctx)
	return cfg.todosV2On() || cfg.restartAutoResumeOn()
}

func (s *Service) runRestartAutoResumeSweep(
	ctx context.Context,
	now time.Time,
	lists machineSessions,
) restartAutoResumeResult {
	var result restartAutoResumeResult
	if s == nil || !s.settings(ctx).restartAutoResumeOn() {
		return result
	}
	st := s.todoRecoveryStore()
	if st == nil {
		return result
	}
	states, err := st.ListTodoRecoveryStates(ctx)
	if err != nil {
		s.logf("restart auto-resume: list states: %v", err)
		return result
	}
	if len(states) == 0 {
		return result
	}
	currentBoot := strings.TrimSpace(s.runtimeBootEpoch())
	if currentBoot == "" {
		return result
	}
	if now.IsZero() {
		now = time.Now().UTC()
	}
	if lists == nil {
		lists = machineSessions{}
	}

	devices := make(map[string]Device)
	for _, d := range s.devices(ctx) {
		devices[d.ID] = d
	}
	asks := s.todoAsks(ctx)
	wantCards := make(map[string]map[string]bool)
	for _, rec := range states {
		if wantCards[rec.MachineID] == nil {
			wantCards[rec.MachineID] = make(map[string]bool)
		}
		wantCards[rec.MachineID][rec.SessionID] = true
	}
	pendingCards := s.pendingOf(wantCards)

	for _, rec := range states {
		todoID := strings.TrimSpace(rec.TodoID)
		machineID := strings.TrimSpace(rec.MachineID)
		sessionID := strings.TrimSpace(rec.SessionID)
		if todoID == "" || machineID == "" || sessionID == "" || strings.TrimSpace(rec.LastActiveBootEpoch) == "" {
			continue
		}
		audit := restartAutoResumeAudit{
			TodoID:    todoID,
			MachineID: machineID,
			SessionID: sessionID,
			At:        now.UTC(),
		}
		device, known := devices[machineID]
		if !known || (!device.Online && !device.Reachable) {
			audit.Action, audit.Reason = "skipped", "machine_offline"
			result.SkippedTodoIDs = append(result.SkippedTodoIDs, todoID)
			result.Audit = append(result.Audit, audit)
			continue
		}

		list, listed := lists[machineID]
		if !listed {
			list.list, list.err = s.sessions(ctx, machineID)
			lists[machineID] = list
		}
		if list.err != nil {
			audit.Action, audit.Reason = "skipped", "sessions_unavailable"
			result.SkippedTodoIDs = append(result.SkippedTodoIDs, todoID)
			result.Audit = append(result.Audit, audit)
			continue
		}
		session, found := findListedSession(list.list, sessionID)
		if !found || session.SessionID != sessionID || session.MachineID != "" && session.MachineID != machineID {
			audit.Action, audit.Reason = "skipped", "session_missing"
			result.SkippedTodoIDs = append(result.SkippedTodoIDs, todoID)
			result.Audit = append(result.Audit, audit)
			continue
		}
		session.MachineID = machineID

		serverRestart := rec.LastActiveBootEpoch != currentBoot
		nodeRestart := !serverRestart && sameBootRestartInterrupted(rec, session)
		if !serverRestart && !nodeRestart {
			continue
		}
		if !restartInterruptedSession(session) {
			audit.Action, audit.Reason = "skipped", "not_restart_interrupted"
			result.SkippedTodoIDs = append(result.SkippedTodoIDs, todoID)
			result.Audit = append(result.Audit, audit)
			continue
		}

		task, ok, readErr := s.todo(ctx, todoID)
		if readErr != nil {
			audit.Action, audit.Reason = "skipped", "todo_unavailable"
			result.SkippedTodoIDs = append(result.SkippedTodoIDs, todoID)
			result.Audit = append(result.Audit, audit)
			continue
		}
		if !ok {
			audit.Action, audit.Reason = "skipped", "todo_missing"
			result.SkippedTodoIDs = append(result.SkippedTodoIDs, todoID)
			result.Audit = append(result.Audit, audit)
			continue
		}
		if reason := restartAutoResumeTaskBlock(task, asks, pendingCards[[2]string{machineID, sessionID}]); reason != "" {
			audit.Action, audit.Reason = "skipped", reason
			result.SkippedTodoIDs = append(result.SkippedTodoIDs, todoID)
			result.Audit = append(result.Audit, audit)
			continue
		}
		agent, linked := findActiveLinkedAgent(task, machineID, sessionID)
		if !linked || isManualTodoAgent(agent) {
			audit.Action, audit.Reason = "skipped", "agent_not_active"
			result.SkippedTodoIDs = append(result.SkippedTodoIDs, todoID)
			result.Audit = append(result.Audit, audit)
			continue
		}

		if rec.RecoveryAttempts >= maxRestartAutoResumeAttempts {
			marked, err := markRestartRecoverySwept(ctx, st, rec, currentBoot, now)
			if err != nil {
				s.logf("restart auto-resume: mark capped todo %s: %v", todoID, err)
			}
			if err != nil || !marked {
				continue
			}
			s.signal(superviseSignal{
				Todo:    task.ID,
				Kind:    sigRecovered,
				Key:     fmt.Sprintf("restart_auto_resume_cap:%s@%s", task.ID, currentBoot),
				At:      now,
				Machine: machineID,
				Session: sessionID,
				Detail: fmt.Sprintf(
					"Automatic restart resume reached the %d-attempt cap for session %s/%s; supervisor review required.",
					maxRestartAutoResumeAttempts, machineID, sessionID,
				),
			})
			audit.Action, audit.Reason, audit.Attempt = "escalated", "attempt_cap", rec.RecoveryAttempts
			result.EscalatedTodoIDs = append(result.EscalatedTodoIDs, todoID)
			result.Audit = append(result.Audit, audit)
			s.logf("restart auto-resume: todo=%s machine=%s session=%s action=escalated reason=attempt_cap attempt=%d",
				todoID, machineID, sessionID, rec.RecoveryAttempts)
			continue
		}
		if rec.LastRecoveredAt != nil && now.Sub(*rec.LastRecoveredAt) < restartAutoResumeCooldown {
			audit.Action, audit.Reason, audit.Attempt = "skipped", "cooldown", rec.RecoveryAttempts
			result.SkippedTodoIDs = append(result.SkippedTodoIDs, todoID)
			result.Audit = append(result.Audit, audit)
			continue
		}

		attempt, err := dispatchRestartRecovery(ctx, st, rec, currentBoot, now, func(attempt int) error {
			return s.sendRestartRecovery(ctx, task, session, formatRestartAutoResumePrompt(attempt, maxRestartAutoResumeAttempts))
		})
		if attempt == 0 {
			if err != nil {
				audit.Action, audit.Reason = "skipped", "attempt_not_recorded"
				result.SkippedTodoIDs = append(result.SkippedTodoIDs, todoID)
				result.Audit = append(result.Audit, audit)
				s.logf("restart auto-resume: record attempt for todo %s: %v", todoID, err)
			}
			continue
		}
		audit.Attempt = attempt
		if err != nil {
			audit.Action, audit.Reason = "skipped", "resume_send_failed"
			result.SkippedTodoIDs = append(result.SkippedTodoIDs, todoID)
			result.Audit = append(result.Audit, audit)
			s.logf("restart auto-resume: todo=%s machine=%s session=%s action=sent-failed reason=%s attempt=%d",
				todoID, machineID, sessionID, clip(oneLine(err.Error()), 240), attempt)
			continue
		}
		audit.Action, audit.Reason = "resumed", "restart_interrupted"
		result.RecoveredTodoIDs = append(result.RecoveredTodoIDs, todoID)
		result.Audit = append(result.Audit, audit)
		s.logf("restart auto-resume: todo=%s machine=%s session=%s action=resumed reason=restart_interrupted attempt=%d",
			todoID, machineID, sessionID, attempt)
	}
	return result
}

// sendRestartRecovery writes to the validated checkpoint session and records its identity on the feed.
func (s *Service) sendRestartRecovery(ctx context.Context, task Todo, session proto.Session, prompt string) error {
	cur, ok := s.todoNow(task.ID)
	if !ok {
		return db.ErrTodoNotFound
	}
	if cur.DoneAt != nil || cur.Cancelled() || !sameTime(cur.ReopenedAt, task.ReopenedAt) {
		return db.ErrTodoCompleted
	}
	if agent, linked := findActiveLinkedAgent(cur, session.MachineID, session.SessionID); !linked || isManualTodoAgent(agent) {
		return errTaskAgentsStopped
	}
	if !stoppedAgent(session) {
		sendCtx, cancel := context.WithTimeout(context.WithoutCancel(ctx), liveSendWait)
		defer cancel()
		if err := s.call(sendCtx, session.MachineID, DeviceSessionSend, sendParams(session.SessionID, prompt, false), nil); err != nil {
			return err
		}
		if _, err := s.appendFeed(sendCtx, task.Origin, feedRouted, task.ID, map[string]string{
			"text": prompt, "from": routedFromAssistant, "machine_id": session.MachineID, "session_id": session.SessionID,
		}); err != nil {
			s.logf("task %s: restart recovery feed: %v", task.ID, err)
		}
		return nil
	}
	device, ok := s.device(ctx, session.MachineID)
	if !ok || !device.Reachable {
		return machineOffline(device.Name)
	}
	why := "a Persona manager or computer restart interrupted this supervised task"
	if err := s.resumeAllowed(ctx, task.Origin, device, session, why, nil, resumeReview{}); err != nil {
		return rpc.NotSent(err)
	}
	_, err := s.resumeAndSend(ctx, task.Origin, device, session, map[string]any{"text": prompt}, why, prompt, "", nil)
	return err
}

func restartAutoResumeTaskBlock(t Todo, asks map[string]todoAsk, cards []proto.Interaction) string {
	if t.DoneAt != nil || t.CancelledAt != nil {
		return "todo_closed"
	}
	if t.Supervision == nil || strings.TrimSpace(t.Origin) == "" {
		return "not_supervised"
	}
	if state := t.Supervision.state(t); state != "" ||
		t.Supervision.State != "" && t.Supervision.State != reviewAccepted && t.Supervision.State != reviewCancelled {
		return "review_or_parked"
	}
	if !isSupervisedRecoverableTodo(t) {
		return "not_supervised"
	}
	if hasPendingOwnerWait(t, asks, cards) {
		return "owner_wait"
	}
	if isRestartConcludedTodo(t) {
		return "concluded"
	}
	return ""
}

func sameBootRestartInterrupted(rec db.TodoRecoveryState, session proto.Session) bool {
	if !restartInterruptedSession(session) {
		return false
	}
	if rec.LastRecoveredAt == nil {
		return true
	}
	return !session.UpdatedAt.IsZero() && session.UpdatedAt.After(*rec.LastRecoveredAt)
}

func restartInterruptedSession(session proto.Session) bool {
	cause := proto.StopUnknown
	if session.Capabilities != nil {
		cause = session.Capabilities.StopCause
	}
	if cause.UserStopped() || cause == proto.StopExit {
		return false
	}
	status := strings.ToLower(strings.TrimSpace(session.Status))
	if status == proto.StatusInterrupted {
		return true
	}
	return (status == proto.StatusIdle || status == proto.StatusDone) && cause == proto.StopRestart
}

func formatRestartAutoResumePrompt(attempt, maxAttempts int) string {
	return fmt.Sprintf(
		"A Persona manager or computer restart interrupted this supervised task (automatic resume attempt %d/%d). "+
			"Verify the workspace, repository and delivery state before continuing. Clean up only stale artifacts from the interrupted run, "+
			"do not repeat completed work, and do not resend an external action whose outcome is uncertain. "+
			"If the current state cannot be proven, report blocked to the supervisor instead of guessing.",
		attempt, maxAttempts,
	)
}
