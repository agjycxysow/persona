package assistant

import (
	"context"
	"encoding/json"
	"testing"
	"time"

	"github.com/nwverse/persona/server/internal/prompts"
	"github.com/nwverse/persona/server/internal/proto"
)

// Match the reported command's executable expansion without private paths or run IDs.
const unattendedCommand = `timeout 30 journalctl --list-boots; timeout 30 journalctl --user -b -1; O=/opt/tools/orca; [ -x "$O" ] && timeout 30 "$O" automations runs --id example --json | grep status`

func unattendedPermissionEnv(t *testing.T, origin string) (*routeEnv, proto.Interaction) {
	t.Helper()
	e := newRouteEnv(t, nil, true)
	convs := []proto.Session{
		{SessionID: "conv1", MachineID: "server", Cwd: assistantHome, Assistant: true, Status: proto.StatusIdle},
		{SessionID: "lead1", MachineID: "server", Cwd: assistantHome, Assistant: true, Status: proto.StatusIdle},
		{SessionID: "scheduled-run", MachineID: "server", Cwd: assistantHome, Assistant: true, Status: proto.StatusWorking},
	}
	e.f.known["scheduled-run"] = true
	e.sessions("server", convs...)
	e.f.setSessions("server", convs...)
	e.f.mu.Lock()
	e.f.items = []proto.Item{{ID: "scheduled-input", Role: "user", Kind: proto.KindText, Text: "Inspect the daily report",
		Source: &proto.MessageSource{Kind: proto.SourcePatrol}}}
	e.f.mu.Unlock()
	if origin != "" {
		e.s.originSet(context.Background(), "server", "scheduled-run", origin, "task_example", "")
	}
	ix := askPermission("ix_unattended", "scheduled-run")
	ix.MachineID, ix.SessionTitle = "server", "assistant"
	ix.ToolInput, _ = json.Marshal(map[string]string{"command": unattendedCommand})
	return e, ix
}

func TestUnattendedAssistantPermissionRoutesAndAnswers(t *testing.T) {
	for _, origin := range []string{OriginTask, OriginInbox, OriginSpawned, OriginExtension, "schedule-book", "scheduled-side-chat", "persisted-origin", "supervised-task"} {
		t.Run(origin, func(t *testing.T) {
			e, ix := unattendedPermissionEnv(t, "")
			ctx := context.Background()
			to := "conv1"
			switch origin {
			case "schedule-book":
				sc := e.s.loadSchedule(ctx)
				sc.mu.Lock()
				sc.tasks = append(sc.tasks, Task{ID: "task_example", Title: "Daily report", Prompt: "inspect status", Repeat: repeatInterval,
					EveryMinutes: 30, Enabled: true, RunMachineID: "server", RunSessionID: ix.SessionID})
				sc.mu.Unlock()
			case "scheduled-side-chat":
				e.s.originSet(ctx, "server", ix.SessionID, OriginUser, "", "")
				sc := e.s.loadSchedule(ctx)
				sc.mu.Lock()
				sc.tasks = append(sc.tasks, Task{ID: "task_example", Title: "Daily report", Prompt: "inspect status", Repeat: repeatInterval,
					EveryMinutes: 30, Enabled: true, MachineID: "server", SessionID: ix.SessionID})
				sc.mu.Unlock()
			case "persisted-origin":
				e.s.originSet(ctx, "server", ix.SessionID, OriginTask, "task_example", "")
				e.s.origins.mu.Lock()
				e.s.origins.loaded, e.s.origins.m = false, nil
				e.s.origins.mu.Unlock()
			case "supervised-task":
				e.s.originSet(ctx, "server", ix.SessionID, OriginTask, "task_example", "")
				if err := e.s.linkTodoAgent(ctx, e.todo.ID, "server", ix.SessionID, "Daily report", assistantHome, "claude"); err != nil {
					t.Fatal(err)
				}
				to = "lead1"
			default:
				e.s.originSet(ctx, "server", ix.SessionID, origin, "task_example", "")
			}
			e.f.mu.Lock()
			switch origin {
			case OriginInbox:
				e.f.items[0].Source = nil
				e.f.items[0].Text = prompts.RenderInboxHandoffNote(prompts.InboxHandoffNote{Language: "English", ID: "example", Title: "Report", Note: "New information"})
			case OriginSpawned:
				e.f.items[0].Source = &proto.MessageSource{Kind: proto.SourceConversation, ConversationID: "conv1"}
			case OriginExtension:
				e.f.items[0].Source = &proto.MessageSource{Kind: proto.SourceExtension}
			}
			e.f.mu.Unlock()
			done := e.raise(ix)
			if got := e.pushesOf(ix.ID); got != 0 {
				t.Fatalf("unattended permission pushed to owner %d times", got)
			}
			e.noticeWith(to, "interaction_id="+ix.ID)
			shown := e.lastShown(ix.ID)
			if !shown.Delegating || !shown.ExpiresAt.Equal(ix.ExpiresAt) {
				t.Fatalf("unattended card lost reviewer or original expiry: %+v", shown)
			}
			// A standalone Agent's short hold must not hand unattended work back to the owner.
			e.s.askTick(ix.CreatedAt.Add(40 * time.Minute))
			if !e.lastShown(ix.ID).Delegating {
				t.Fatal("unattended card became owner work when the standalone hold elapsed")
			}
			args := map[string]any{"machine": ix.MachineID, "session_id": ix.SessionID, "interaction_id": ix.ID, "allow": true, "reason": "Reviewed the read-only investigation"}
			if _, err := runJSON(t, e.s, ix.SessionID, "interaction_answer", args); err == nil {
				t.Fatal("source approved its own permission")
			}
			if to == "conv1" {
				if _, err := runJSON(t, e.s, "lead1", "interaction_answer", args); err == nil {
					t.Fatal("unrelated leader approved the permission")
				}
			}
			args["session_id"] = "wrong-source"
			if _, err := runJSON(t, e.s, to, "interaction_answer", args); err == nil {
				t.Fatal("reviewer answered with a mismatched source")
			}
			args["session_id"] = ix.SessionID
			if _, err := runJSON(t, e.s, to, "interaction_answer", args); err != nil {
				t.Fatal(err)
			}
			got := answerOf(t, done)
			if got.Allow == nil || !*got.Allow || got.AnsweredBy != proto.AnsweredByAssistant || got.UserAllowed() || e.pushesOf(ix.ID) != 0 {
				t.Fatalf("reviewer's answer lost authority or pushed to owner: %+v", got)
			}
		})
	}
}

func TestUnattendedPermissionRestoresAndExpiresWithoutOwner(t *testing.T) {
	e, ix := unattendedPermissionEnv(t, OriginTask)
	// Keep the recipient busy while restoring so the obsolete queued wake can be inspected.
	e.supervisorState(proto.StatusWorking, proto.StatusIdle)
	done := e.raise(ix)
	var old relayMsg
	waitFor(t, "unattended wake queued", func() bool {
		for _, msg := range queuedRelays(e.s, "conv1") {
			if msg.Card == ix.ID {
				old = msg
				return true
			}
		}
		return false
	})
	e.s.fleet.mu.Lock()
	e.s.fleet.interactions[ix.ID].route = nil
	e.s.fleet.mu.Unlock()
	e.s.origins.mu.Lock()
	e.s.origins.loaded, e.s.origins.m = false, nil
	e.s.origins.mu.Unlock()
	if !e.s.restoreRoute(context.Background(), ix) {
		t.Fatal("unattended permission lost its route after restart")
	}
	if _, ok := e.s.pendingStandalonePermission("conv1", old, time.Now()); ok {
		t.Fatal("obsolete wake still owns the restored card")
	}
	if err := e.s.resolve(ix.ID, proto.Resolution{Dismiss: true, Reason: proto.DismissedExpired}); err != nil {
		t.Fatal(err)
	}
	if got := answerOf(t, done); got.Allow != nil || got.Outcome() != proto.OutcomeExpired || e.pushesOf(ix.ID) != 0 {
		t.Fatalf("expiry authorized or pushed: %+v", got)
	}
}

func TestUnattendedPermissionWithoutReviewerClosesUnanswered(t *testing.T) {
	e, ix := unattendedPermissionEnv(t, OriginTask)
	setSettings(t, e.s, func(v *Settings) { v.Main, v.Leaders = "", nil })
	// Resolution can finish before raise observes the pending card.
	got, err := e.s.waitInteraction(context.Background(), ix)
	if err != nil || got.Allow != nil || !got.Dismiss || e.pushesOf(ix.ID) != 0 {
		t.Fatalf("no-reviewer result = %+v, %v, pushes=%d", got, err, e.pushesOf(ix.ID))
	}
}

func TestScheduledConversationOwnerTurnKeepsImmediateApproval(t *testing.T) {
	for _, queued := range []bool{false, true} {
		t.Run(map[bool]string{false: "later owner turn", true: "owner joins scheduled turn"}[queued], func(t *testing.T) {
			e, ix := unattendedPermissionEnv(t, OriginTask)
			// Keep the routine binding too: both historical markers must lose to current owner input.
			sc := e.s.loadSchedule(context.Background())
			sc.mu.Lock()
			sc.tasks = append(sc.tasks, Task{ID: "task_example", RunMachineID: "server", RunSessionID: ix.SessionID})
			sc.mu.Unlock()
			e.f.mu.Lock()
			e.f.items = append(e.f.items, proto.Item{ID: "owner-input", ClientMsgID: "owner-message", Role: "user", Kind: proto.KindText,
				Text: "Please investigate this with me", Queued: queued})
			e.f.mu.Unlock()
			// No in-memory owner presence is needed: the transcript survives a manager restart.
			e.s.origins.mu.Lock()
			e.s.origins.loaded, e.s.origins.m = false, nil
			e.s.origins.mu.Unlock()
			done := e.raise(ix)
			if e.lastShown(ix.ID).Delegating || e.pushesOf(ix.ID) != 1 {
				t.Fatalf("historical routine binding captured the owner turn: pushes=%d", e.pushesOf(ix.ID))
			}
			if _, err := runJSON(t, e.s, "conv1", "interaction_answer", map[string]any{"machine": ix.MachineID,
				"session_id": ix.SessionID, "interaction_id": ix.ID, "allow": true}); err == nil {
				t.Fatal("main answered the owner's current turn")
			}
			allow := true
			if err := e.s.resolve(ix.ID, proto.Resolution{Allow: &allow}); err != nil {
				t.Fatal(err)
			}
			answerOf(t, done)

			// The next scheduled round is unattended again in that same conversation.
			e.f.mu.Lock()
			e.f.items = e.f.items[:1]
			e.f.mu.Unlock()
			ix.ID = "ix_next_scheduled_round"
			done = e.raise(ix)
			e.noticeWith("conv1", "interaction_id="+ix.ID)
			if _, err := runJSON(t, e.s, "conv1", "interaction_answer", map[string]any{"machine": ix.MachineID,
				"session_id": ix.SessionID, "interaction_id": ix.ID, "allow": false, "reason": "Use a simpler diagnostic command"}); err != nil {
				t.Fatal(err)
			}
			if got := answerOf(t, done); got.Allow == nil || *got.Allow || got.AnsweredBy != proto.AnsweredByAssistant || e.pushesOf(ix.ID) != 0 {
				t.Fatalf("next scheduled round did not retain the reviewer's denial: %+v", got)
			}
		})
	}
}

func TestUnattendedPermissionMissingCurrentTurnClosesUnanswered(t *testing.T) {
	e, ix := unattendedPermissionEnv(t, OriginTask)
	e.f.mu.Lock()
	e.f.items = nil
	e.f.mu.Unlock()
	got, err := e.s.waitInteraction(context.Background(), ix)
	if err != nil || got.Allow != nil || !got.Dismiss || e.pushesOf(ix.ID) != 0 {
		t.Fatalf("missing-turn result = %+v, %v, pushes=%d", got, err, e.pushesOf(ix.ID))
	}
}

func TestUnattendedReviewerCannotAllowWithoutCurrentInput(t *testing.T) {
	for _, missing := range []string{"read-failed", "empty", "no-input", "unmarked-input"} {
		t.Run(missing, func(t *testing.T) {
			e, ix := unattendedPermissionEnv(t, OriginTask)
			done := e.raise(ix)
			e.noticeWith("conv1", "interaction_id="+ix.ID)
			e.f.mu.Lock()
			switch missing {
			case "read-failed":
				e.f.itemsFail = 100
			case "empty":
				e.f.items = nil
			case "no-input":
				e.f.items = []proto.Item{{Role: "assistant", Kind: proto.KindText, Text: "Inspecting status"}}
			case "unmarked-input":
				e.f.items = []proto.Item{{Role: "user", Kind: proto.KindText, Text: "Inspecting status"}}
			}
			e.f.mu.Unlock()
			args := map[string]any{"machine": ix.MachineID, "session_id": ix.SessionID, "interaction_id": ix.ID, "allow": true}
			if _, err := runJSON(t, e.s, "conv1", "interaction_answer", args); err == nil {
				t.Fatal("reviewer approved after current input became unavailable")
			}
			if _, pending := e.s.pendingIx(ix.ID); !pending {
				t.Fatal("failed proof resolved the pending permission")
			}
			select {
			case got := <-done:
				t.Fatalf("failed proof completed a permission: %+v", got)
			default:
			}
			// The same reviewer may still deny: this does not execute the command.
			args["allow"], args["reason"] = false, "Cannot verify the current input"
			if _, err := runJSON(t, e.s, "conv1", "interaction_answer", args); err != nil {
				t.Fatal(err)
			}
			if got := answerOf(t, done); got.Allow == nil || *got.Allow || got.UserAllowed() || got.AnsweredBy != proto.AnsweredByAssistant || e.pushesOf(ix.ID) != 0 {
				t.Fatalf("missing proof became authorization or owner work: %+v", got)
			}
		})
	}
}

func TestInteractiveAssistantPermissionStillBelongsToOwner(t *testing.T) {
	for _, origin := range []string{"", OriginUser, OriginChannel, OriginLarkAgent, "unknown", "other-machine"} {
		t.Run(origin, func(t *testing.T) {
			e, ix := unattendedPermissionEnv(t, origin)
			if origin == "other-machine" {
				e.s.originSet(context.Background(), "mac", ix.SessionID, OriginTask, "task_elsewhere", "")
			}
			done := e.raise(ix)
			if e.lastShown(ix.ID).Delegating || e.pushesOf(ix.ID) != 1 {
				t.Fatalf("interactive side-chat behavior changed: pushes=%d", e.pushesOf(ix.ID))
			}
			if _, err := runJSON(t, e.s, "conv1", "interaction_answer", map[string]any{"machine": ix.MachineID,
				"session_id": ix.SessionID, "interaction_id": ix.ID, "allow": true}); err == nil {
				t.Fatal("main answered the owner's interactive approval")
			}
			allow := true
			if err := e.s.resolve(ix.ID, proto.Resolution{Allow: &allow}); err != nil {
				t.Fatal(err)
			}
			answerOf(t, done)
		})
	}
}

func TestUnattendedPermissionPreservesOwnerBoundaries(t *testing.T) {
	for _, boundary := range []string{"secret", "form", "outward", "spending", "delete", "private"} {
		t.Run(boundary, func(t *testing.T) {
			e, ix := unattendedPermissionEnv(t, OriginTask)
			switch boundary {
			case "secret":
				ix.Secret = true
			case "form":
				ix.Fields = []proto.Field{{Key: "account", Label: "Account"}}
			case "outward":
				ix.OutwardWrite = true
			case "spending":
				ix.DecisionClass = proto.DecisionMoney
			case "delete":
				ix.Summary = "delete user records permanently"
			case "private":
				ix.Private = true
			}
			done := e.raise(ix)
			wantPushes := 1
			if ix.Private {
				wantPushes = 0
			}
			if e.lastShown(ix.ID).Delegating || e.pushesOf(ix.ID) != wantPushes {
				t.Fatalf("owner boundary changed: delegating=%v pushes=%d", e.lastShown(ix.ID).Delegating, e.pushesOf(ix.ID))
			}
			if _, err := runJSON(t, e.s, "conv1", "interaction_answer", map[string]any{"machine": ix.MachineID,
				"session_id": ix.SessionID, "interaction_id": ix.ID, "allow": true}); err == nil {
				t.Fatal("reviewer approved an owner-only card")
			}
			if err := e.s.resolve(ix.ID, proto.Resolution{Dismiss: true}); err != nil {
				t.Fatal(err)
			}
			answerOf(t, done)
		})
	}
}
