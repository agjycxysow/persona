package collab_test

import (
	"context"
	"errors"
	"fmt"
	"path/filepath"
	"sync"
	"testing"
	"time"

	"github.com/nwverse/persona/server/internal/collab"
	"github.com/nwverse/persona/server/internal/collabwire"
	"github.com/nwverse/persona/server/internal/wireids"
)

type fakeClock struct {
	mu  sync.Mutex
	now time.Time
}

func newFakeClock() *fakeClock {
	return &fakeClock{now: time.Date(2026, 11, 30, 12, 0, 0, 0, time.UTC)}
}

func (c *fakeClock) Now() time.Time {
	c.mu.Lock()
	defer c.mu.Unlock()
	return c.now
}

func (c *fakeClock) Advance(d time.Duration) {
	c.mu.Lock()
	defer c.mu.Unlock()
	c.now = c.now.Add(d)
}

func setupStandardGroup(t *testing.T, store collab.Store, clock *fakeClock, policy collabwire.RunPolicy) (*collab.Engine, collabwire.Group, *[]collabwire.CollabEvent) {
	t.Helper()
	ctx := context.Background()
	var (
		evMu   sync.Mutex
		events []collabwire.CollabEvent
	)
	eng := collab.NewEngine(
		store,
		collab.WithClock(clock.Now),
		collab.WithEventListener(func(ev collabwire.CollabEvent) {
			evMu.Lock()
			events = append(events, ev)
			evMu.Unlock()
		}),
	)
	g, err := eng.CreateGroup(ctx, collabwire.CreateGroupRequest{
		ID:            "grp_core",
		Name:          "Kernel Architecture",
		Topic:         "Multi-agent scheduling invariants",
		Visibility:    collabwire.GroupVisibilityPrivate,
		DefaultPolicy: policy,
	})
	if err != nil {
		t.Fatalf("CreateGroup: %v", err)
	}
	members := []collabwire.AddMemberRequest{
		{
			GroupID:       g.ID,
			ParticipantID: "p_owner",
			DisplayName:   "Owner",
			Kind:          collabwire.ParticipantKindHuman,
			Role:          collabwire.GroupMemberRoleOwner,
		},
		{
			GroupID:       g.ID,
			ParticipantID: "p_coder",
			DisplayName:   "Coder",
			Kind:          collabwire.ParticipantKindCodingAgent,
			Role:          collabwire.GroupMemberRoleMember,
			Binding: collabwire.ParticipantBinding{
				EndpointKind: collabwire.BindingEndpointKindCodingA2a,
				Capabilities: []collabwire.BindingCapability{
					collabwire.BindingCapabilityStructuredReply,
					collabwire.BindingCapabilityNonImpersonatingSend,
					collabwire.BindingCapabilityScopedContext,
				},
			},
		},
		{
			GroupID:       g.ID,
			ParticipantID: "p_reviewer",
			DisplayName:   "Reviewer",
			Kind:          collabwire.ParticipantKindPersonaAgent,
			Role:          collabwire.GroupMemberRoleReviewer,
			Binding: collabwire.ParticipantBinding{
				EndpointKind: collabwire.BindingEndpointKindPersonaConversation,
				Capabilities: []collabwire.BindingCapability{
					collabwire.BindingCapabilityStructuredReply,
					collabwire.BindingCapabilityNonImpersonatingSend,
				},
			},
		},
		{
			GroupID:       g.ID,
			ParticipantID: "p_observer",
			DisplayName:   "ObserverBot",
			Kind:          collabwire.ParticipantKindPersonaAgent,
			Role:          collabwire.GroupMemberRoleObserver,
		},
	}
	for _, m := range members {
		if _, err := eng.AddMember(ctx, m); err != nil {
			t.Fatalf("AddMember(%s): %v", m.ParticipantID, err)
		}
	}
	return eng, g, &events
}

func TestLinearSerialMentionHandoff(t *testing.T) {
	ctx := context.Background()
	clock := newFakeClock()
	eng, g, _ := setupStandardGroup(t, collab.NewMemoryStore(), clock, collabwire.RunPolicy{
		Mode: collabwire.RunPolicyModeLinear,
	})

	// Multi-mention (@p_coder @p_reviewer @p_observer) schedules serially; observer is skipped.
	postRes, err := eng.PostMessage(ctx, collabwire.PostMessageRequest{
		GroupID:  g.ID,
		SenderID: "p_owner",
		Text:     "Please check the WAL patch @p_coder and then @p_reviewer (cc @p_observer)",
		ClientID: "01937d10-0001-7000-8000-000000000010",
	})
	if err != nil {
		t.Fatalf("PostMessage: %v", err)
	}
	if postRes.Run == nil || postRes.Run.ActiveTurn == nil {
		t.Fatal("expected active linear run with a single active TurnPermit")
	}
	turn1 := *postRes.Run.ActiveTurn
	if turn1.SpeakerID != "p_coder" {
		t.Fatalf("expected p_coder to hold first TurnPermit, got %s", turn1.SpeakerID)
	}
	if len(postRes.Run.PendingQueue) != 1 || postRes.Run.PendingQueue[0] != "p_reviewer" {
		t.Fatalf("expected [p_reviewer] in pending queue (observer excluded), got %v", postRes.Run.PendingQueue)
	}

	// Out-of-turn speaker is rejected.
	forged := turn1
	forged.SpeakerID = "p_reviewer"
	if _, err := eng.SubmitTurn(ctx, collabwire.SubmitTurnRequest{
		Permit: forged,
		Text:   "Jumping the queue",
	}); !errors.Is(err, collab.ErrUnauthorizedSpeaker) {
		t.Fatalf("expected ErrUnauthorizedSpeaker for out-of-turn agent, got %v", err)
	}

	// Scoped context pack contains room messages without leaking private transcripts.
	ctxPack, err := eng.BuildTurnContext(ctx, turn1)
	if err != nil {
		t.Fatalf("BuildTurnContext: %v", err)
	}
	if len(ctxPack.RecentMessages) != 1 || ctxPack.GroupName != "Kernel Architecture" {
		t.Fatalf("unexpected context pack: %+v", ctxPack)
	}

	// p_coder completes Turn 1 -> p_reviewer receives Turn 2.
	clock.Advance(2 * time.Second)
	step1, err := eng.SubmitTurn(ctx, collabwire.SubmitTurnRequest{
		Permit:       turn1,
		Text:         "Implemented WAL batching; p99 dropped to 3.9ms.",
		ReplyTo:      postRes.Message.ID,
		EvidenceRefs: []string{"bench://wal/1"},
	})
	if err != nil {
		t.Fatalf("SubmitTurn(p_coder): %v", err)
	}
	if step1.Run.Status != collabwire.GroupRunStatusRunning || step1.Run.ActiveTurn == nil {
		t.Fatalf("expected run still running for p_reviewer, got %+v", step1.Run)
	}
	turn2 := *step1.Run.ActiveTurn
	if turn2.SpeakerID != "p_reviewer" || turn2.TurnID == turn1.TurnID {
		t.Fatalf("expected distinct TurnPermit for p_reviewer, got %+v", turn2)
	}

	// Replaying turn1 is idempotent and does not re-issue or duplicate messages.
	replay1, err := eng.SubmitTurn(ctx, collabwire.SubmitTurnRequest{
		Permit: turn1,
		Text:   "Implemented WAL batching; p99 dropped to 3.9ms.",
	})
	if err != nil {
		t.Fatalf("SubmitTurn replay: %v", err)
	}
	if !replay1.DedupeHit || replay1.Message.ID != step1.Message.ID {
		t.Fatalf("expected idempotent replay hit, got %+v", replay1)
	}

	// p_reviewer finishes Turn 2 -> queue drains and run converges cleanly.
	clock.Advance(2 * time.Second)
	step2, err := eng.SubmitTurn(ctx, collabwire.SubmitTurnRequest{
		Permit: turn2,
		Text:   "LGTM, recovery invariants hold.",
	})
	if err != nil {
		t.Fatalf("SubmitTurn(p_reviewer): %v", err)
	}
	if step2.Run.Status != collabwire.GroupRunStatusConverged || step2.Run.StopReason != collabwire.RunStopReasonCompleted || step2.Run.ActiveTurn != nil {
		t.Fatalf("expected completed linear run with nil ActiveTurn, got %+v", step2.Run)
	}
	updatedGroup, err := eng.GetGroup(ctx, g.ID)
	if err != nil {
		t.Fatalf("GetGroup: %v", err)
	}
	if updatedGroup.ActiveRunID != "" {
		t.Fatalf("expected group.ActiveRunID cleared on completion, got %q", updatedGroup.ActiveRunID)
	}
}

func TestVisibilityReactionsAndReadReceiptsNeverWakeAgents(t *testing.T) {
	ctx := context.Background()
	clock := newFakeClock()
	eng, g, _ := setupStandardGroup(t, collab.NewMemoryStore(), clock, collabwire.RunPolicy{
		Mode: collabwire.RunPolicyModeLinear,
	})

	res, err := eng.PostMessage(ctx, collabwire.PostMessageRequest{
		GroupID:  g.ID,
		SenderID: "p_owner",
		Text:     "Sharing background notes for everyone in the room.",
	})
	if err != nil {
		t.Fatalf("PostMessage: %v", err)
	}
	if res.Run != nil {
		t.Fatalf("plain unmentioned message must not wake any agent, got run %+v", res.Run)
	}

	if _, err := eng.ToggleReaction(ctx, collabwire.ToggleReactionRequest{
		GroupID:   g.ID,
		MessageID: res.Message.ID,
		ActorID:   "p_owner",
		Key:       "agree",
	}); err != nil {
		t.Fatalf("ToggleReaction: %v", err)
	}
	if _, err := eng.AddAnnotation(ctx, collabwire.AddAnnotationRequest{
		GroupID:   g.ID,
		MessageID: res.Message.ID,
		ActorID:   "p_owner",
		Kind:      collabwire.AnnotationKindComment,
		Text:      "Pinning context",
	}); err != nil {
		t.Fatalf("AddAnnotation: %v", err)
	}
	if err := eng.MarkGroupRead(ctx, g.ID, "p_owner", res.Message.Position); err != nil {
		t.Fatalf("MarkGroupRead: %v", err)
	}

	afterGroup, err := eng.GetGroup(ctx, g.ID)
	if err != nil {
		t.Fatalf("GetGroup: %v", err)
	}
	if afterGroup.ActiveRunID != "" {
		t.Fatalf("reactions, annotations, and read receipts must never wake agents; got ActiveRunID=%s", afterGroup.ActiveRunID)
	}
}

func TestLinearPingPongStormAndCausalBudgetGuardrails(t *testing.T) {
	t.Run("ping_pong_storm_guardrail", func(t *testing.T) {
		ctx := context.Background()
		clock := newFakeClock()
		eng, g, _ := setupStandardGroup(t, collab.NewMemoryStore(), clock, collabwire.RunPolicy{
			Mode:               collabwire.RunPolicyModeLinear,
			MaxAutoHandoffs:    10,
			MaxPingPongPerPair: 2,
		})

		start, err := eng.PostMessage(ctx, collabwire.PostMessageRequest{
			GroupID:  g.ID,
			SenderID: "p_owner",
			Text:     "@p_coder kick off check",
		})
		if err != nil {
			t.Fatalf("PostMessage: %v", err)
		}
		permit := *start.Run.ActiveTurn

		// Hop 1: coder -> reviewer
		r1, err := eng.SubmitTurn(ctx, collabwire.SubmitTurnRequest{Permit: permit, Text: "@p_reviewer thoughts?"})
		if err != nil {
			t.Fatalf("hop 1: %v", err)
		}
		// Hop 2: reviewer -> coder (1st ping-pong cycle: coder -> reviewer -> coder)
		r2, err := eng.SubmitTurn(ctx, collabwire.SubmitTurnRequest{Permit: *r1.Run.ActiveTurn, Text: "@p_coder what about edge case?"})
		if err != nil {
			t.Fatalf("hop 2: %v", err)
		}
		// Hop 3: coder -> reviewer
		r3, err := eng.SubmitTurn(ctx, collabwire.SubmitTurnRequest{Permit: *r2.Run.ActiveTurn, Text: "@p_reviewer fixed, check again?"})
		if err != nil {
			t.Fatalf("hop 3: %v", err)
		}
		// Hop 4: reviewer -> coder (2nd consecutive ping-pong cycle -> trips MaxPingPongPerPair=2!)
		r4, err := eng.SubmitTurn(ctx, collabwire.SubmitTurnRequest{Permit: *r3.Run.ActiveTurn, Text: "@p_coder back to you again!"})
		if err != nil {
			t.Fatalf("hop 4: %v", err)
		}
		if r4.Run.Status != collabwire.GroupRunStatusStopped || r4.Run.StopReason != collabwire.RunStopReasonPingPongGuardrail || r4.Run.ActiveTurn != nil {
			t.Fatalf("expected ping_pong_guardrail stop, got status=%s reason=%s active=%v",
				r4.Run.Status, r4.Run.StopReason, r4.Run.ActiveTurn)
		}
	})

	t.Run("causal_budget_exhausted_guardrail", func(t *testing.T) {
		ctx := context.Background()
		clock := newFakeClock()
		eng, g, _ := setupStandardGroup(t, collab.NewMemoryStore(), clock, collabwire.RunPolicy{
			Mode:               collabwire.RunPolicyModeLinear,
			MaxAutoHandoffs:    2,
			MaxPingPongPerPair: 10,
		})
		if _, err := eng.AddMember(ctx, collabwire.AddMemberRequest{
			GroupID:       g.ID,
			ParticipantID: "p_lead",
			DisplayName:   "Lead",
			Kind:          collabwire.ParticipantKindLeaderAgent,
			Role:          collabwire.GroupMemberRoleMember,
		}); err != nil {
			t.Fatalf("AddMember(p_lead): %v", err)
		}

		start, err := eng.PostMessage(ctx, collabwire.PostMessageRequest{
			GroupID:  g.ID,
			SenderID: "p_owner",
			Text:     "@p_coder start",
		})
		if err != nil {
			t.Fatalf("PostMessage: %v", err)
		}
		// Handoff 1: coder -> reviewer (CausalHops=1 <= 2)
		h1, err := eng.SubmitTurn(ctx, collabwire.SubmitTurnRequest{Permit: *start.Run.ActiveTurn, Text: "@p_reviewer step 1"})
		if err != nil {
			t.Fatalf("h1: %v", err)
		}
		// Handoff 2: reviewer -> lead (CausalHops=2 <= 2)
		h2, err := eng.SubmitTurn(ctx, collabwire.SubmitTurnRequest{Permit: *h1.Run.ActiveTurn, Text: "@p_lead step 2"})
		if err != nil {
			t.Fatalf("h2: %v", err)
		}
		// Handoff 3: lead -> coder (CausalHops=3 > MaxAutoHandoffs=2 -> stops!)
		h3, err := eng.SubmitTurn(ctx, collabwire.SubmitTurnRequest{Permit: *h2.Run.ActiveTurn, Text: "@p_coder step 3"})
		if err != nil {
			t.Fatalf("h3: %v", err)
		}
		if h3.Run.Status != collabwire.GroupRunStatusStopped || h3.Run.StopReason != collabwire.RunStopReasonCausalBudgetExhausted {
			t.Fatalf("expected causal_budget_exhausted stop, got status=%s reason=%s", h3.Run.Status, h3.Run.StopReason)
		}
	})

	t.Run("wall_clock_timeout_guardrail", func(t *testing.T) {
		ctx := context.Background()
		clock := newFakeClock()
		eng, g, _ := setupStandardGroup(t, collab.NewMemoryStore(), clock, collabwire.RunPolicy{
			Mode:           collabwire.RunPolicyModeLinear,
			MaxWallClockMs: 5_000,
		})
		start, err := eng.PostMessage(ctx, collabwire.PostMessageRequest{
			GroupID:  g.ID,
			SenderID: "p_owner",
			Text:     "@p_coder quick check",
		})
		if err != nil {
			t.Fatalf("PostMessage: %v", err)
		}
		clock.Advance(6 * time.Second)
		res, err := eng.SubmitTurn(ctx, collabwire.SubmitTurnRequest{
			Permit: *start.Run.ActiveTurn,
			Text:   "Too late",
		})
		if !errors.Is(err, collab.ErrGuardrailTripped) {
			t.Fatalf("expected ErrGuardrailTripped on wall-clock timeout, got %v", err)
		}
		if res.Run.Status != collabwire.GroupRunStatusStopped || res.Run.StopReason != collabwire.RunStopReasonTimeoutGuardrail {
			t.Fatalf("expected timeout_guardrail stop, got %+v", res.Run)
		}
	})
}

func TestOwnerTakeoverEpochFenceAndQuarantine(t *testing.T) {
	ctx := context.Background()
	clock := newFakeClock()
	eng, g, _ := setupStandardGroup(t, collab.NewMemoryStore(), clock, collabwire.RunPolicy{
		Mode: collabwire.RunPolicyModeLinear,
	})

	start, err := eng.PostMessage(ctx, collabwire.PostMessageRequest{
		GroupID:  g.ID,
		SenderID: "p_owner",
		Text:     "@p_coder @p_reviewer analyze migration",
	})
	if err != nil {
		t.Fatalf("PostMessage: %v", err)
	}
	stalePermit := *start.Run.ActiveTurn

	// Owner hits Takeover before p_coder finishes.
	clock.Advance(time.Second)
	afterGroup, pausedRun, err := eng.Takeover(ctx, g.ID, "p_owner", "changing direction")
	if err != nil {
		t.Fatalf("Takeover: %v", err)
	}
	if afterGroup.Epoch != 2 || pausedRun == nil || pausedRun.Status != collabwire.GroupRunStatusPaused || pausedRun.ActiveTurn != nil || len(pausedRun.PendingQueue) != 0 {
		t.Fatalf("unexpected post-takeover state: group=%+v run=%+v", afterGroup, pausedRun)
	}

	// Late remote reply carrying epoch=1 arrives -> quarantined with ReturnedAfterTakeover=true and 0 advances.
	lateRes, err := eng.SubmitTurn(ctx, collabwire.SubmitTurnRequest{
		Permit: stalePermit,
		Text:   "Late analysis from epoch 1 that must not wake @p_reviewer",
	})
	if err != nil {
		t.Fatalf("SubmitTurn(stale): %v", err)
	}
	if !lateRes.Quarantined || !lateRes.Message.ReturnedAfterTakeover {
		t.Fatalf("expected late turn to be quarantined with ReturnedAfterTakeover=true, got %+v", lateRes)
	}
	if lateRes.Run.ActiveTurn != nil {
		t.Fatalf("expected 0 post-takeover turn advances, got %+v", lateRes.Run.ActiveTurn)
	}

	// Start a new run in epoch 2 and verify quarantined message is omitted from agent context packs.
	nextPost, err := eng.PostMessage(ctx, collabwire.PostMessageRequest{
		GroupID:  g.ID,
		SenderID: "p_owner",
		Text:     "@p_reviewer fresh prompt in epoch 2",
	})
	if err != nil {
		t.Fatalf("PostMessage epoch 2: %v", err)
	}
	if nextPost.Run == nil || nextPost.Run.Epoch != 2 || nextPost.Run.ActiveTurn.SpeakerID != "p_reviewer" {
		t.Fatalf("expected epoch 2 run for p_reviewer, got %+v", nextPost.Run)
	}
	pack, err := eng.BuildTurnContext(ctx, *nextPost.Run.ActiveTurn)
	if err != nil {
		t.Fatalf("BuildTurnContext epoch 2: %v", err)
	}
	for _, m := range pack.RecentMessages {
		if m.ReturnedAfterTakeover {
			t.Fatalf("quarantined post-takeover message leaked into new run context pack: %+v", m)
		}
	}
}

func TestEnsemblePersonalAgentDegradesToOwnerRelayDraft(t *testing.T) {
	ctx := context.Background()
	clock := newFakeClock()
	eng, g, _ := setupStandardGroup(t, collab.NewMemoryStore(), clock, collabwire.RunPolicy{
		Mode: collabwire.RunPolicyModeLinear,
	})
	// Add an Ensemble personal agent without structured_reply / non_impersonating_send.
	if _, err := eng.AddMember(ctx, collabwire.AddMemberRequest{
		GroupID:       g.ID,
		ParticipantID: "p_muse",
		DisplayName:   "MuseBot",
		Kind:          collabwire.ParticipantKindPersonalAgent,
		Role:          collabwire.GroupMemberRoleMember,
		Binding: collabwire.ParticipantBinding{
			EndpointKind: collabwire.BindingEndpointKindEnsembleRelay,
			Capabilities: []collabwire.BindingCapability{collabwire.BindingCapabilityScopedContext},
		},
	}); err != nil {
		t.Fatalf("AddMember(p_muse): %v", err)
	}

	res, err := eng.PostMessage(ctx, collabwire.PostMessageRequest{
		GroupID:  g.ID,
		SenderID: "p_owner",
		Text:     "@p_muse draft external note",
	})
	if err != nil {
		t.Fatalf("PostMessage: %v", err)
	}
	if res.Run != nil {
		t.Fatalf("unnegotiated personal agent must not receive autonomous run/turn, got %+v", res.Run)
	}
	if len(res.RelayDrafts) != 1 || res.RelayDrafts[0].Kind != collabwire.GroupMessageKindRelayDraft {
		t.Fatalf("expected 1 relay_draft message for owner confirmation, got %+v", res.RelayDrafts)
	}
}

func TestFileStorePersistenceAndConcurrentRaceSafety(t *testing.T) {
	ctx := context.Background()
	snapPath := filepath.Join(t.TempDir(), "collab_state.json")
	store1, err := collab.NewFileStore(snapPath)
	if err != nil {
		t.Fatalf("NewFileStore: %v", err)
	}
	clock := newFakeClock()
	eng1, g, _ := setupStandardGroup(t, store1, clock, collabwire.RunPolicy{Mode: collabwire.RunPolicyModeLinear})

	var wg sync.WaitGroup
	for i := 0; i < 12; i++ {
		wg.Add(1)
		go func(idx int) {
			defer wg.Done()
			_, err := eng1.PostMessage(ctx, collabwire.PostMessageRequest{
				GroupID:  g.ID,
				SenderID: "p_owner",
				Text:     fmt.Sprintf("concurrent note %d", idx),
				ClientID: wireids.ClientMsgID(fmt.Sprintf("01937d10-0001-7000-8000-%012d", idx)),
			})
			if err != nil {
				t.Errorf("concurrent PostMessage(%d): %v", idx, err)
			}
		}(i)
	}
	wg.Wait()

	// Reload from disk snapshot and verify all 12 messages persisted with unique positions 1..12.
	store2, err := collab.NewFileStore(snapPath)
	if err != nil {
		t.Fatalf("reload NewFileStore: %v", err)
	}
	eng2 := collab.NewEngine(store2, collab.WithClock(clock.Now))
	msgs, _, _, err := eng2.ListGroupMessages(ctx, g.ID, 0, 0, 50)
	if err != nil {
		t.Fatalf("ListGroupMessages after reload: %v", err)
	}
	if len(msgs) != 12 {
		t.Fatalf("expected 12 persisted messages after reload, got %d", len(msgs))
	}
	for i, m := range msgs {
		if m.Position != int64(i+1) {
			t.Fatalf("expected strictly monotonic position %d, got %d", i+1, m.Position)
		}
	}
}

func TestLinearActiveRunReconcilesNewMentionsWithoutParallelRun(t *testing.T) {
	t.Run("queues_mention_onto_active_run_and_preserves_causal_budget", func(t *testing.T) {
		ctx := context.Background()
		clock := newFakeClock()
		store := collab.NewMemoryStore()
		eng, g, _ := setupStandardGroup(t, store, clock, collabwire.RunPolicy{
			Mode:               collabwire.RunPolicyModeLinear,
			MaxAutoHandoffs:    2,
			MaxPingPongPerPair: 10,
		})

		first, err := eng.PostMessage(ctx, collabwire.PostMessageRequest{
			GroupID:  g.ID,
			SenderID: "p_owner",
			Text:     "@p_coder start investigating",
		})
		if err != nil || first.Run == nil || first.Run.ActiveTurn == nil {
			t.Fatalf("initial PostMessage: %+v (%v)", first, err)
		}
		run1ID := first.Run.ID
		permit1 := *first.Run.ActiveTurn

		// Second @mention while linear run is active must reconcile into run1 without issuing a second permit.
		clock.Advance(time.Second)
		second, err := eng.PostMessage(ctx, collabwire.PostMessageRequest{
			GroupID:  g.ID,
			SenderID: "p_owner",
			Text:     "@p_reviewer please also review once coder finishes",
		})
		if err != nil {
			t.Fatalf("second PostMessage: %v", err)
		}
		if second.Run == nil || second.Run.ID != run1ID {
			t.Fatalf("expected second mention to reconcile into %s, got %+v", run1ID, second.Run)
		}
		if second.Run.ActiveTurn == nil || second.Run.ActiveTurn.TurnID != permit1.TurnID || second.Run.ActiveTurn.SpeakerID != "p_coder" {
			t.Fatalf("expected single active permit unchanged (%+v), got %+v", permit1, second.Run.ActiveTurn)
		}
		if len(second.Run.PendingQueue) != 1 || second.Run.PendingQueue[0] != "p_reviewer" {
			t.Fatalf("expected p_reviewer queued on existing run, got %v", second.Run.PendingQueue)
		}
		runs, err := store.ListRunsByGroup(ctx, g.ID)
		if err != nil || len(runs) != 1 {
			t.Fatalf("expected exactly 1 run in group (no orphan run), got %d (%v)", len(runs), err)
		}
		grpNow, _ := eng.GetGroup(ctx, g.ID)
		if grpNow.ActiveRunID != run1ID {
			t.Fatalf("expected group.ActiveRunID=%s preserved, got %s", run1ID, grpNow.ActiveRunID)
		}

		// Handoff 1 (CausalHops=1): coder -> reviewer
		h1, err := eng.SubmitTurn(ctx, collabwire.SubmitTurnRequest{Permit: permit1, Text: "@p_reviewer handoff 1"})
		if err != nil {
			t.Fatalf("handoff 1: %v", err)
		}
		// Handoff 2 (CausalHops=2): reviewer -> coder
		h2, err := eng.SubmitTurn(ctx, collabwire.SubmitTurnRequest{Permit: *h1.Run.ActiveTurn, Text: "@p_coder handoff 2"})
		if err != nil {
			t.Fatalf("handoff 2: %v", err)
		}
		// Mid-run human @mention must NOT reset CausalHops.
		mid, err := eng.PostMessage(ctx, collabwire.PostMessageRequest{
			GroupID:  g.ID,
			SenderID: "p_owner",
			Text:     "@p_reviewer check note",
		})
		if err != nil || mid.Run == nil || mid.Run.ID != run1ID || mid.Run.CausalHops != 2 {
			t.Fatalf("expected CausalHops=2 preserved on %s, got %+v (%v)", run1ID, mid.Run, err)
		}
		// Handoff 3 (CausalHops=3 > MaxAutoHandoffs=2) MUST still trip causal_budget_exhausted.
		h3, err := eng.SubmitTurn(ctx, collabwire.SubmitTurnRequest{Permit: *h2.Run.ActiveTurn, Text: "@p_reviewer handoff 3"})
		if err != nil {
			t.Fatalf("handoff 3: %v", err)
		}
		if h3.Run.Status != collabwire.GroupRunStatusStopped || h3.Run.StopReason != collabwire.RunStopReasonCausalBudgetExhausted {
			t.Fatalf("expected causal_budget_exhausted stop, got status=%s reason=%s", h3.Run.Status, h3.Run.StopReason)
		}
	})

	t.Run("mid_run_mention_preserves_ping_pong_guardrail_and_takeover", func(t *testing.T) {
		ctx := context.Background()
		clock := newFakeClock()
		store := collab.NewMemoryStore()
		eng, g, _ := setupStandardGroup(t, store, clock, collabwire.RunPolicy{
			Mode:               collabwire.RunPolicyModeLinear,
			MaxAutoHandoffs:    10,
			MaxPingPongPerPair: 2,
		})

		start, err := eng.PostMessage(ctx, collabwire.PostMessageRequest{
			GroupID:  g.ID,
			SenderID: "p_owner",
			Text:     "@p_coder check",
		})
		if err != nil {
			t.Fatalf("start: %v", err)
		}
		r1, err := eng.SubmitTurn(ctx, collabwire.SubmitTurnRequest{Permit: *start.Run.ActiveTurn, Text: "@p_reviewer ping 1"})
		if err != nil {
			t.Fatalf("r1: %v", err)
		}
		r2, err := eng.SubmitTurn(ctx, collabwire.SubmitTurnRequest{Permit: *r1.Run.ActiveTurn, Text: "@p_coder pong 1"})
		if err != nil {
			t.Fatalf("r2: %v", err)
		}
		// Interleaved owner @mention must not break ping-pong detection.
		if _, err := eng.PostMessage(ctx, collabwire.PostMessageRequest{
			GroupID:  g.ID,
			SenderID: "p_owner",
			Text:     "@p_coder quick follow-up",
		}); err != nil {
			t.Fatalf("interleaved mention: %v", err)
		}
		r3, err := eng.SubmitTurn(ctx, collabwire.SubmitTurnRequest{Permit: *r2.Run.ActiveTurn, Text: "@p_reviewer ping 2"})
		if err != nil {
			t.Fatalf("r3: %v", err)
		}
		r4, err := eng.SubmitTurn(ctx, collabwire.SubmitTurnRequest{Permit: *r3.Run.ActiveTurn, Text: "@p_coder pong 2"})
		if err != nil {
			t.Fatalf("r4: %v", err)
		}
		if r4.Run.Status != collabwire.GroupRunStatusStopped || r4.Run.StopReason != collabwire.RunStopReasonPingPongGuardrail {
			t.Fatalf("expected ping_pong_guardrail stop, got status=%s reason=%s", r4.Run.Status, r4.Run.StopReason)
		}

		// Start a new run, enqueue via second @mention, then Takeover must halt the single active run and quarantine its permit.
		next, err := eng.PostMessage(ctx, collabwire.PostMessageRequest{
			GroupID:  g.ID,
			SenderID: "p_owner",
			Text:     "@p_coder investigate",
		})
		if err != nil {
			t.Fatalf("next run: %v", err)
		}
		activePermit := *next.Run.ActiveTurn
		if _, err := eng.PostMessage(ctx, collabwire.PostMessageRequest{
			GroupID:  g.ID,
			SenderID: "p_owner",
			Text:     "@p_reviewer standby",
		}); err != nil {
			t.Fatalf("enqueue standby: %v", err)
		}
		_, pausedRun, err := eng.Takeover(ctx, g.ID, "p_owner", "stop everything")
		if err != nil || pausedRun == nil || pausedRun.ID != next.Run.ID || pausedRun.ActiveTurn != nil || len(pausedRun.PendingQueue) != 0 {
			t.Fatalf("expected Takeover to stop single run %s, got %+v (%v)", next.Run.ID, pausedRun, err)
		}
		late, err := eng.SubmitTurn(ctx, collabwire.SubmitTurnRequest{Permit: activePermit, Text: "late after takeover"})
		if err != nil || !late.Quarantined || late.Run.ActiveTurn != nil {
			t.Fatalf("expected late turn quarantined with no advance, got %+v (%v)", late, err)
		}
	})
}

func TestAddMemberUpdatePreservesJoinedAtOrderAndDoesNotReemitJoin(t *testing.T) {
	ctx := context.Background()
	clock := newFakeClock()
	var joinEvents int
	eng := collab.NewEngine(
		collab.NewMemoryStore(),
		collab.WithClock(clock.Now),
		collab.WithEventListener(func(ev collabwire.CollabEvent) {
			if ev.Kind == collabwire.CollabEventKindMemberJoined {
				joinEvents++
			}
		}),
	)

	g, err := eng.CreateGroup(ctx, collabwire.CreateGroupRequest{
		ID:   "grp_members",
		Name: "Member Ordering",
	})
	if err != nil {
		t.Fatalf("CreateGroup: %v", err)
	}

	if _, err := eng.AddMember(ctx, collabwire.AddMemberRequest{
		GroupID: g.ID, ParticipantID: "p_owner", DisplayName: "Owner",
		Kind: collabwire.ParticipantKindHuman, Role: collabwire.GroupMemberRoleOwner,
	}); err != nil {
		t.Fatalf("AddMember(p_owner): %v", err)
	}
	clock.Advance(10 * time.Second)
	coderOrig, err := eng.AddMember(ctx, collabwire.AddMemberRequest{
		GroupID: g.ID, ParticipantID: "p_coder", DisplayName: "Coder",
		Kind: collabwire.ParticipantKindCodingAgent, Role: collabwire.GroupMemberRoleMember,
	})
	if err != nil {
		t.Fatalf("AddMember(p_coder): %v", err)
	}
	clock.Advance(10 * time.Second)
	if _, err := eng.AddMember(ctx, collabwire.AddMemberRequest{
		GroupID: g.ID, ParticipantID: "p_reviewer", DisplayName: "Reviewer",
		Kind: collabwire.ParticipantKindPersonaAgent, Role: collabwire.GroupMemberRoleReviewer,
	}); err != nil {
		t.Fatalf("AddMember(p_reviewer): %v", err)
	}
	if joinEvents != 3 {
		t.Fatalf("expected 3 initial member_joined events, got %d", joinEvents)
	}

	// Update existing member p_coder at a later timestamp: JoinedAt, ListMembers order, and member_joined count must hold.
	clock.Advance(30 * time.Second)
	coderUpdated, err := eng.AddMember(ctx, collabwire.AddMemberRequest{
		GroupID:       g.ID,
		ParticipantID: "p_coder",
		DisplayName:   "Coder Pro",
		Avatar:        "https://example.invalid/coder-pro.png",
		Kind:          collabwire.ParticipantKindCodingAgent,
		Role:          collabwire.GroupMemberRoleChair,
		Binding: collabwire.ParticipantBinding{
			EndpointKind: collabwire.BindingEndpointKindCodingA2a,
			Capabilities: []collabwire.BindingCapability{
				collabwire.BindingCapabilityStructuredReply,
				collabwire.BindingCapabilityNonImpersonatingSend,
			},
		},
	})
	if err != nil {
		t.Fatalf("AddMember(update p_coder): %v", err)
	}
	if !coderUpdated.JoinedAt.Equal(coderOrig.JoinedAt) {
		t.Fatalf("expected JoinedAt preserved (%s), got %s", coderOrig.JoinedAt, coderUpdated.JoinedAt)
	}
	if coderUpdated.DisplayName != "Coder Pro" || coderUpdated.Role != collabwire.GroupMemberRoleChair || coderUpdated.Avatar != "https://example.invalid/coder-pro.png" {
		t.Fatalf("expected updated member fields persisted, got %+v", coderUpdated)
	}
	if joinEvents != 3 {
		t.Fatalf("updating an existing member must not re-emit member_joined; got %d events", joinEvents)
	}

	members, err := eng.ListMembers(ctx, g.ID)
	if err != nil {
		t.Fatalf("ListMembers: %v", err)
	}
	if len(members) != 3 || members[0].ParticipantID != "p_owner" || members[1].ParticipantID != "p_coder" || members[2].ParticipantID != "p_reviewer" {
		t.Fatalf("expected ListMembers order [p_owner p_coder p_reviewer] preserved, got %+v", members)
	}
}

type testLinearPolicyKernel struct{}

func (testLinearPolicyKernel) Mode() collabwire.RunPolicyMode { return collabwire.RunPolicyModeLinear }

func (testLinearPolicyKernel) Eligible(_ collabwire.RunPolicy, members []collabwire.GroupMember) []collabwire.ParticipantID {
	var out []collabwire.ParticipantID
	for _, m := range members {
		if m.Kind != collabwire.ParticipantKindHuman && m.Role != collabwire.GroupMemberRoleObserver {
			out = append(out, m.ParticipantID)
		}
	}
	return out
}

func (testLinearPolicyKernel) Schedule(_ collabwire.GroupRun, _ []collabwire.GroupMember, requested []collabwire.ParticipantID) []collabwire.ParticipantID {
	return requested
}

func (testLinearPolicyKernel) BuildContext(group collabwire.Group, run collabwire.GroupRun, permit collabwire.TurnPermit, messages []collabwire.GroupMessage) collabwire.TurnContextPack {
	return collabwire.TurnContextPack{
		Permit:         permit,
		GroupName:      group.Name,
		Topic:          run.Topic,
		RecentMessages: messages,
	}
}

func (testLinearPolicyKernel) Reduce(run collabwire.GroupRun, _ collabwire.GroupMessage, _ []collabwire.GroupMember) collabwire.GroupRun {
	return run
}

func (testLinearPolicyKernel) ShouldStop(_ collabwire.GroupRun, _ []collabwire.GroupMessage, _ time.Time) (bool, collabwire.RunStopReason) {
	return false, ""
}

func TestBuildTurnContextConcurrentWithRegisterPolicyKernel(t *testing.T) {
	ctx := context.Background()
	clock := newFakeClock()
	eng, g, _ := setupStandardGroup(t, collab.NewMemoryStore(), clock, collabwire.RunPolicy{
		Mode: collabwire.RunPolicyModeLinear,
	})

	start, err := eng.PostMessage(ctx, collabwire.PostMessageRequest{
		GroupID:  g.ID,
		SenderID: "p_owner",
		Text:     "@p_coder concurrent context build check",
	})
	if err != nil || start.Run == nil || start.Run.ActiveTurn == nil {
		t.Fatalf("PostMessage: %+v (%v)", start, err)
	}
	permit := *start.Run.ActiveTurn

	var wg sync.WaitGroup
	for i := 0; i < 4; i++ {
		wg.Add(1)
		go func() {
			defer wg.Done()
			for j := 0; j < 100; j++ {
				eng.RegisterPolicyKernel(testLinearPolicyKernel{})
			}
		}()
	}
	for i := 0; i < 4; i++ {
		wg.Add(1)
		go func() {
			defer wg.Done()
			for j := 0; j < 100; j++ {
				pack, err := eng.BuildTurnContext(ctx, permit)
				if err != nil {
					t.Errorf("BuildTurnContext: %v", err)
					return
				}
				if pack.GroupName != g.Name {
					t.Errorf("unexpected GroupName %q", pack.GroupName)
					return
				}
			}
		}()
	}
	wg.Wait()
}

func TestTakeoverRestrictedToOwnerRole(t *testing.T) {
	ctx := context.Background()
	clock := newFakeClock()
	eng, g, _ := setupStandardGroup(t, collab.NewMemoryStore(), clock, collabwire.RunPolicy{
		Mode: collabwire.RunPolicyModeLinear,
	})

	for _, m := range []collabwire.AddMemberRequest{
		{
			GroupID: g.ID, ParticipantID: "p_human_member", DisplayName: "Alice",
			Kind: collabwire.ParticipantKindHuman, Role: collabwire.GroupMemberRoleMember,
		},
		{
			GroupID: g.ID, ParticipantID: "p_human_reviewer", DisplayName: "Bob",
			Kind: collabwire.ParticipantKindHuman, Role: collabwire.GroupMemberRoleReviewer,
		},
		{
			GroupID: g.ID, ParticipantID: "p_human_observer", DisplayName: "Carol",
			Kind: collabwire.ParticipantKindHuman, Role: collabwire.GroupMemberRoleObserver,
		},
		{
			GroupID: g.ID, ParticipantID: "p_delegated_owner", DisplayName: "OwnerDelegate",
			Kind: collabwire.ParticipantKindLeaderAgent, Role: collabwire.GroupMemberRoleOwner,
		},
	} {
		if _, err := eng.AddMember(ctx, m); err != nil {
			t.Fatalf("AddMember(%s): %v", m.ParticipantID, err)
		}
	}

	start, err := eng.PostMessage(ctx, collabwire.PostMessageRequest{
		GroupID:  g.ID,
		SenderID: "p_owner",
		Text:     "@p_coder check storage layout",
	})
	if err != nil || start.Run == nil || start.Run.ActiveTurn == nil {
		t.Fatalf("PostMessage: %+v (%v)", start, err)
	}

	// Non-owner humans, non-owner agents, and non-members must all be rejected without mutating epoch or active run.
	for _, actor := range []collabwire.ParticipantID{
		"p_human_member",
		"p_human_reviewer",
		"p_human_observer",
		"p_coder",
		"p_outsider",
	} {
		if _, _, err := eng.Takeover(ctx, g.ID, actor, "unauthorized takeover attempt"); !errors.Is(err, collab.ErrUnauthorizedSpeaker) {
			t.Fatalf("Takeover(%s): expected ErrUnauthorizedSpeaker, got %v", actor, err)
		}
	}
	grpUnchanged, _ := eng.GetGroup(ctx, g.ID)
	runUnchanged, _ := eng.GetRun(ctx, start.Run.ID)
	if grpUnchanged.Epoch != 1 || grpUnchanged.ActiveRunID != start.Run.ID || runUnchanged.ActiveTurn == nil {
		t.Fatalf("rejected Takeover mutated group/run state: group=%+v run=%+v", grpUnchanged, runUnchanged)
	}

	// Human owner succeeds.
	afterOwner, paused1, err := eng.Takeover(ctx, g.ID, "p_owner", "owner pause")
	if err != nil || afterOwner.Epoch != 2 || paused1 == nil || paused1.Status != collabwire.GroupRunStatusPaused {
		t.Fatalf("Takeover(p_owner): group=%+v run=%+v err=%v", afterOwner, paused1, err)
	}

	// Non-human participant holding explicit owner role also succeeds.
	next, err := eng.PostMessage(ctx, collabwire.PostMessageRequest{
		GroupID:  g.ID,
		SenderID: "p_owner",
		Text:     "@p_coder resume check",
	})
	if err != nil || next.Run == nil {
		t.Fatalf("second PostMessage: %+v (%v)", next, err)
	}
	afterDelegate, paused2, err := eng.Takeover(ctx, g.ID, "p_delegated_owner", "delegate owner pause")
	if err != nil || afterDelegate.Epoch != 3 || paused2 == nil || paused2.Status != collabwire.GroupRunStatusPaused {
		t.Fatalf("Takeover(p_delegated_owner): group=%+v run=%+v err=%v", afterDelegate, paused2, err)
	}
}

func TestSubmitTurnEnforcesGroupOwnershipAndQuarantineBounds(t *testing.T) {
	ctx := context.Background()
	clock := newFakeClock()
	eng, g, _ := setupStandardGroup(t, collab.NewMemoryStore(), clock, collabwire.RunPolicy{
		Mode: collabwire.RunPolicyModeLinear,
	})

	other, err := eng.CreateGroup(ctx, collabwire.CreateGroupRequest{
		ID:         "grp_other",
		Name:       "Other Group",
		Visibility: collabwire.GroupVisibilityPrivate,
		DefaultPolicy: collabwire.RunPolicy{
			Mode: collabwire.RunPolicyModeLinear,
		},
	})
	if err != nil {
		t.Fatalf("CreateGroup(grp_other): %v", err)
	}
	for _, m := range []collabwire.AddMemberRequest{
		{GroupID: other.ID, ParticipantID: "p_owner", DisplayName: "Owner", Kind: collabwire.ParticipantKindHuman, Role: collabwire.GroupMemberRoleOwner},
		{GroupID: other.ID, ParticipantID: "p_coder", DisplayName: "Coder", Kind: collabwire.ParticipantKindCodingAgent, Role: collabwire.GroupMemberRoleMember},
	} {
		if _, err := eng.AddMember(ctx, m); err != nil {
			t.Fatalf("AddMember(%s in other): %v", m.ParticipantID, err)
		}
	}
	if _, _, err := eng.Takeover(ctx, other.ID, "p_owner", "advance other epoch"); err != nil {
		t.Fatalf("Takeover(other): %v", err)
	}

	// Run 1 in grp_core starts and completes cleanly in epoch 1.
	r1Post, err := eng.PostMessage(ctx, collabwire.PostMessageRequest{
		GroupID:  g.ID,
		SenderID: "p_owner",
		Text:     "@p_coder finish task 1",
	})
	if err != nil || r1Post.Run == nil || r1Post.Run.ActiveTurn == nil {
		t.Fatalf("r1 PostMessage: %+v (%v)", r1Post, err)
	}
	r1Permit := *r1Post.Run.ActiveTurn

	// Cross-group BuildTurnContext and SubmitTurn referencing grp_core's run under grp_other must fail with ErrNotFound.
	crossPermit := r1Permit
	crossPermit.GroupID = other.ID
	if _, err := eng.BuildTurnContext(ctx, crossPermit); !errors.Is(err, collab.ErrNotFound) {
		t.Fatalf("BuildTurnContext cross-group: got %v, want ErrNotFound", err)
	}
	if _, err := eng.SubmitTurn(ctx, collabwire.SubmitTurnRequest{
		Permit: crossPermit,
		Text:   "Cross-group injection",
	}); !errors.Is(err, collab.ErrNotFound) {
		t.Fatalf("SubmitTurn cross-group: got %v, want ErrNotFound", err)
	}

	r1Done, err := eng.SubmitTurn(ctx, collabwire.SubmitTurnRequest{
		Permit: r1Permit,
		Text:   "Task 1 done.",
	})
	if err != nil || r1Done.Run.Status != collabwire.GroupRunStatusConverged {
		t.Fatalf("r1 SubmitTurn: %+v (%v)", r1Done, err)
	}

	// Forged cross-group or cross-speaker replay of a completed turn must not hit cached dedupe.
	if _, err := eng.SubmitTurn(ctx, collabwire.SubmitTurnRequest{
		Permit: crossPermit,
		Text:   "Cross-group replay",
	}); !errors.Is(err, collab.ErrNotFound) {
		t.Fatalf("SubmitTurn cross-group replay: got %v, want ErrNotFound", err)
	}
	wrongSpeakerReplay := r1Permit
	wrongSpeakerReplay.SpeakerID = "p_reviewer"
	if _, err := eng.SubmitTurn(ctx, collabwire.SubmitTurnRequest{
		Permit: wrongSpeakerReplay,
		Text:   "Wrong-speaker replay",
	}); err == nil {
		t.Fatal("SubmitTurn wrong-speaker replay succeeded unexpectedly")
	}

	// Run 2 starts in epoch 1, and owner takes over (advancing grp_core to epoch 2).
	r2Post, err := eng.PostMessage(ctx, collabwire.PostMessageRequest{
		GroupID:  g.ID,
		SenderID: "p_owner",
		Text:     "@p_coder start task 2",
	})
	if err != nil || r2Post.Run == nil || r2Post.Run.ActiveTurn == nil {
		t.Fatalf("r2 PostMessage: %+v (%v)", r2Post, err)
	}
	revokedPermit := *r2Post.Run.ActiveTurn
	if _, _, err := eng.Takeover(ctx, g.ID, "p_owner", "pause task 2"); err != nil {
		t.Fatalf("Takeover(r2): %v", err)
	}

	// Historical completed Run 1 was not stopped by takeover; a new stale-epoch turn against Run 1 must be rejected.
	staleCompleted := r1Permit
	staleCompleted.TurnID = "turn_unissued_on_r1"
	if _, err := eng.SubmitTurn(ctx, collabwire.SubmitTurnRequest{
		Permit: staleCompleted,
		Text:   "Late write onto already-completed run 1",
	}); !errors.Is(err, collab.ErrStaleTurnPermit) {
		t.Fatalf("SubmitTurn on completed run after later takeover: got %v, want ErrStaleTurnPermit", err)
	}

	// Observer, non-holder speaker, fabricated TurnID, and non-stale epoch on taken-over Run 2 must all be rejected.
	obsPermit := revokedPermit
	obsPermit.SpeakerID = "p_observer"
	if _, err := eng.SubmitTurn(ctx, collabwire.SubmitTurnRequest{
		Permit: obsPermit,
		Text:   "Observer turn",
	}); !errors.Is(err, collab.ErrUnauthorizedSpeaker) {
		t.Fatalf("observer SubmitTurn: got %v, want ErrUnauthorizedSpeaker", err)
	}

	nonHolder := revokedPermit
	nonHolder.SpeakerID = "p_reviewer"
	if _, err := eng.SubmitTurn(ctx, collabwire.SubmitTurnRequest{
		Permit: nonHolder,
		Text:   "Reviewer never held permit",
	}); !errors.Is(err, collab.ErrUnauthorizedSpeaker) {
		t.Fatalf("non-holder SubmitTurn: got %v, want ErrUnauthorizedSpeaker", err)
	}

	forgedTurnID := revokedPermit
	forgedTurnID.TurnID = "turn_forged"
	if _, err := eng.SubmitTurn(ctx, collabwire.SubmitTurnRequest{
		Permit: forgedTurnID,
		Text:   "Forged turn ID",
	}); !errors.Is(err, collab.ErrStaleTurnPermit) {
		t.Fatalf("forged TurnID SubmitTurn: got %v, want ErrStaleTurnPermit", err)
	}

	nonStaleEpoch := revokedPermit
	nonStaleEpoch.Epoch = 2
	if _, err := eng.SubmitTurn(ctx, collabwire.SubmitTurnRequest{
		Permit: nonStaleEpoch,
		Text:   "Claiming new epoch on paused run",
	}); !errors.Is(err, collab.ErrStaleTurnPermit) {
		t.Fatalf("non-stale epoch SubmitTurn: got %v, want ErrStaleTurnPermit", err)
	}

	// Genuine revoked permit from epoch 1 is still quarantined cleanly.
	quarantined, err := eng.SubmitTurn(ctx, collabwire.SubmitTurnRequest{
		Permit: revokedPermit,
		Text:   "Genuine in-flight reply from epoch 1",
	})
	if err != nil || !quarantined.Quarantined || !quarantined.Message.ReturnedAfterTakeover {
		t.Fatalf("expected genuine revoked permit to be quarantined, got %+v (%v)", quarantined, err)
	}
}

func TestConcurrentTakeoverAndSubmitTurnRaceSafety(t *testing.T) {
	ctx := context.Background()
	clock := newFakeClock()
	eng, g, _ := setupStandardGroup(t, collab.NewMemoryStore(), clock, collabwire.RunPolicy{
		Mode: collabwire.RunPolicyModeLinear,
	})

	// Race concurrent Takeover and SubmitTurn calls across multiple epochs.
	for round := 0; round < 24; round++ {
		post, err := eng.PostMessage(ctx, collabwire.PostMessageRequest{
			GroupID:  g.ID,
			SenderID: "p_owner",
			Text:     fmt.Sprintf("@p_coder race round %d", round),
		})
		if err != nil || post.Run == nil || post.Run.ActiveTurn == nil {
			t.Fatalf("round %d PostMessage: %+v (%v)", round, post, err)
		}
		permit := *post.Run.ActiveTurn

		startGate := make(chan struct{})
		var wg sync.WaitGroup
		wg.Add(3)
		go func() {
			defer wg.Done()
			<-startGate
			_, _, _ = eng.Takeover(ctx, g.ID, "p_owner", "concurrent takeover")
		}()
		go func() {
			defer wg.Done()
			<-startGate
			_, _ = eng.SubmitTurn(ctx, collabwire.SubmitTurnRequest{
				Permit: permit,
				Text:   "concurrent holder reply",
			})
		}()
		go func() {
			defer wg.Done()
			<-startGate
			forged := permit
			forged.SpeakerID = "p_reviewer"
			_, _ = eng.SubmitTurn(ctx, collabwire.SubmitTurnRequest{
				Permit: forged,
				Text:   "concurrent non-holder reply",
			})
		}()
		close(startGate)
		wg.Wait()

		// Ensure the group has no active run before starting the next round.
		grpNow, err := eng.GetGroup(ctx, g.ID)
		if err != nil {
			t.Fatalf("round %d GetGroup: %v", round, err)
		}
		if grpNow.ActiveRunID != "" {
			if _, _, err := eng.Takeover(ctx, g.ID, "p_owner", "clear active run"); err != nil {
				t.Fatalf("round %d cleanup Takeover: %v", round, err)
			}
		}
	}

	// Exercise bounded eviction past 512 revoked permits and verify newest revoked permit remains enforced.
	var newestPermit collabwire.TurnPermit
	for i := 0; i < 530; i++ {
		post, err := eng.PostMessage(ctx, collabwire.PostMessageRequest{
			GroupID:  g.ID,
			SenderID: "p_owner",
			Text:     fmt.Sprintf("@p_coder bounded eviction %d", i),
		})
		if err != nil || post.Run == nil || post.Run.ActiveTurn == nil {
			t.Fatalf("eviction %d PostMessage: %+v (%v)", i, post, err)
		}
		newestPermit = *post.Run.ActiveTurn
		if _, _, err := eng.Takeover(ctx, g.ID, "p_owner", "evict check"); err != nil {
			t.Fatalf("eviction %d Takeover: %v", i, err)
		}
	}
	forgedNewest := newestPermit
	forgedNewest.SpeakerID = "p_reviewer"
	if _, err := eng.SubmitTurn(ctx, collabwire.SubmitTurnRequest{
		Permit: forgedNewest,
		Text:   "wrong speaker on newest",
	}); !errors.Is(err, collab.ErrUnauthorizedSpeaker) {
		t.Fatalf("newest revoked permit wrong speaker: got %v, want ErrUnauthorizedSpeaker", err)
	}
	if res, err := eng.SubmitTurn(ctx, collabwire.SubmitTurnRequest{
		Permit: newestPermit,
		Text:   "holder reply on newest",
	}); err != nil || !res.Quarantined {
		t.Fatalf("newest revoked permit quarantine: %+v (%v)", res, err)
	}
}
