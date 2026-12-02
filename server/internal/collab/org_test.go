package collab_test

import (
	"context"
	"errors"
	"testing"

	"github.com/nwverse/persona/server/internal/collab"
	"github.com/nwverse/persona/server/internal/collabwire"
)

func TestOrgTreeAcyclicitySingleParentAndVersionedReorg(t *testing.T) {
	ctx := context.Background()
	clock := newFakeClock()
	eng := collab.NewEngine(collab.NewMemoryStore(), collab.WithClock(clock.Now))
	const cycle collabwire.OrgCycleID = "2026-Q4"

	nodes := []collabwire.CreateOrgNodeRequest{
		{ID: "org_root", Name: "Engineering", Kind: collabwire.OrgNodeKindOrganization, OwnerParticipantID: "p_vp"},
		{ID: "org_infra", Name: "Core Infra", Kind: collabwire.OrgNodeKindDepartment, OwnerParticipantID: "p_dir", LeaderID: "ldr_infra"},
		{ID: "org_storage", Name: "Storage Direction", Kind: collabwire.OrgNodeKindDirection, OwnerParticipantID: "p_lead"},
		{ID: "org_wal", Name: "WAL Kernel Team", Kind: collabwire.OrgNodeKindTeam, OwnerParticipantID: "p_coder"},
		{ID: "org_sec", Name: "Security Review Team", Kind: collabwire.OrgNodeKindTeam, OwnerParticipantID: "p_sec"},
	}
	for _, n := range nodes {
		if _, err := eng.CreateOrgNode(ctx, n); err != nil {
			t.Fatalf("CreateOrgNode(%s): %v", n.ID, err)
		}
	}

	// 1. Reject self-reporting edge.
	if _, err := eng.AddReportingEdge(ctx, collabwire.AddReportingEdgeRequest{
		ChildNodeID:  "org_root",
		ParentNodeID: "org_root",
		Kind:         collabwire.OrgEdgeKindReporting,
		CycleID:      cycle,
	}); !errors.Is(err, collab.ErrSelfReportingEdge) {
		t.Fatalf("expected ErrSelfReportingEdge, got %v", err)
	}

	// 2. Build valid reporting tree: org_wal -> org_storage -> org_infra -> org_root, plus org_sec -> org_root.
	edges := [][2]collabwire.OrgNodeID{
		{"org_infra", "org_root"},
		{"org_storage", "org_infra"},
		{"org_wal", "org_storage"},
		{"org_sec", "org_root"},
	}
	for _, pair := range edges {
		if _, err := eng.AddReportingEdge(ctx, collabwire.AddReportingEdgeRequest{
			ChildNodeID:  pair[0],
			ParentNodeID: pair[1],
			Kind:         collabwire.OrgEdgeKindReporting,
			CycleID:      cycle,
		}); err != nil {
			t.Fatalf("AddReportingEdge(%s -> %s): %v", pair[0], pair[1], err)
		}
	}

	// 3. Reject second active administrative reporting parent in the same cycle (single-parent tree constraint).
	if _, err := eng.AddReportingEdge(ctx, collabwire.AddReportingEdgeRequest{
		ChildNodeID:  "org_wal",
		ParentNodeID: "org_sec",
		Kind:         collabwire.OrgEdgeKindReporting,
		CycleID:      cycle,
	}); !errors.Is(err, collab.ErrDuplicateReportingParent) {
		t.Fatalf("expected ErrDuplicateReportingParent, got %v", err)
	}

	// 4. Cross-team collaboration uses dotted_collab without violating single reporting parent, while still checking DAG acyclicity.
	if _, err := eng.AddReportingEdge(ctx, collabwire.AddReportingEdgeRequest{
		ChildNodeID:  "org_wal",
		ParentNodeID: "org_sec",
		Kind:         collabwire.OrgEdgeKindDottedCollab,
		CycleID:      cycle,
	}); err != nil {
		t.Fatalf("AddReportingEdge(dotted_collab): %v", err)
	}
	if _, err := eng.AddReportingEdge(ctx, collabwire.AddReportingEdgeRequest{
		ChildNodeID:  "org_sec",
		ParentNodeID: "org_wal",
		Kind:         collabwire.OrgEdgeKindDottedCollab,
		CycleID:      cycle,
	}); !errors.Is(err, collab.ErrCycleDetected) {
		t.Fatalf("expected ErrCycleDetected on dotted_collab cycle, got %v", err)
	}

	// 5. Reject direct 2-node and deep 4-node cycles during both AddReportingEdge and ReassignReportingParent.
	if _, err := eng.AddReportingEdge(ctx, collabwire.AddReportingEdgeRequest{
		ChildNodeID:  "org_root",
		ParentNodeID: "org_wal",
		Kind:         collabwire.OrgEdgeKindReporting,
		CycleID:      cycle,
	}); !errors.Is(err, collab.ErrCycleDetected) {
		t.Fatalf("expected ErrCycleDetected on 4-node cycle org_root -> org_wal, got %v", err)
	}
	if _, err := eng.ReassignReportingParent(ctx, collabwire.ReassignParentRequest{
		ChildNodeID:  "org_infra",
		ParentNodeID: "org_wal",
		CycleID:      cycle,
	}); !errors.Is(err, collab.ErrCycleDetected) {
		t.Fatalf("expected ErrCycleDetected when reorg moves ancestor under its descendant, got %v", err)
	}

	// 6. Valid versioned reorg: move org_wal directly under org_sec -> preserves inactive v1 edge and activates v2 edge.
	reorgEdge, err := eng.ReassignReportingParent(ctx, collabwire.ReassignParentRequest{
		ChildNodeID:  "org_wal",
		ParentNodeID: "org_sec",
		CycleID:      cycle,
	})
	if err != nil {
		t.Fatalf("ReassignReportingParent: %v", err)
	}
	if reorgEdge.Version != 2 || !reorgEdge.Active {
		t.Fatalf("expected active v2 reporting edge after reorg, got %+v", reorgEdge)
	}
	walNode, err := eng.GetOrgNode(ctx, "org_wal")
	if err != nil || walNode.Version != 2 {
		t.Fatalf("expected org_wal version incremented to 2, got %+v (%v)", walNode, err)
	}

	ancestors, err := eng.OrgAncestors(ctx, "org_wal", cycle)
	if err != nil {
		t.Fatalf("OrgAncestors: %v", err)
	}
	if len(ancestors) != 2 || ancestors[0].ID != "org_sec" || ancestors[1].ID != "org_root" {
		t.Fatalf("expected ancestors [org_sec, org_root], got %+v", ancestors)
	}
	subtree, err := eng.OrgSubtree(ctx, "org_root", cycle)
	if err != nil {
		t.Fatalf("OrgSubtree: %v", err)
	}
	if len(subtree) != 4 {
		t.Fatalf("expected 4 descendants under org_root, got %d", len(subtree))
	}
	history, err := eng.ListReportingHistory(ctx, cycle, false)
	if err != nil {
		t.Fatalf("ListReportingHistory: %v", err)
	}
	inactiveCount := 0
	for _, h := range history {
		if !h.Active && h.ChildNodeID == "org_wal" && h.ParentNodeID == "org_storage" && h.Version == 1 {
			inactiveCount++
		}
	}
	if inactiveCount != 1 {
		t.Fatalf("expected historical v1 edge preserved as inactive, got history=%+v", history)
	}
}

func TestManyToManyLinksReportingIsolationAndOKRInvariants(t *testing.T) {
	ctx := context.Background()
	clock := newFakeClock()
	eng, g1, _ := setupStandardGroup(t, collab.NewMemoryStore(), clock, collabwire.RunPolicy{Mode: collabwire.RunPolicyModeLinear})

	g2, err := eng.CreateGroup(ctx, collabwire.CreateGroupRequest{
		ID:            "grp_incident",
		Name:          "Incident War Room",
		Visibility:    collabwire.GroupVisibilityPrivate,
		DefaultPolicy: collabwire.RunPolicy{Mode: collabwire.RunPolicyModeRoundtable, ChairID: "p_owner"},
	})
	if err != nil {
		t.Fatalf("CreateGroup(g2): %v", err)
	}

	// Create 2 OrgNodes: parent VP node (p_vp) and subordinate Storage node (p_coder).
	if _, err := eng.CreateOrgNode(ctx, collabwire.CreateOrgNodeRequest{
		ID:                 "org_vp",
		Name:               "VP Engineering",
		Kind:               collabwire.OrgNodeKindOrganization,
		OwnerParticipantID: "p_vp",
	}); err != nil {
		t.Fatalf("CreateOrgNode(org_vp): %v", err)
	}
	if _, err := eng.CreateOrgNode(ctx, collabwire.CreateOrgNodeRequest{
		ID:                 "org_sub",
		Name:               "Storage Team",
		Kind:               collabwire.OrgNodeKindTeam,
		OwnerParticipantID: "p_coder",
		LeaderID:           "ldr_storage",
	}); err != nil {
		t.Fatalf("CreateOrgNode(org_sub): %v", err)
	}
	if _, err := eng.AddReportingEdge(ctx, collabwire.AddReportingEdgeRequest{
		ChildNodeID:  "org_sub",
		ParentNodeID: "org_vp",
		Kind:         collabwire.OrgEdgeKindReporting,
		CycleID:      "2026-Q4",
	}); err != nil {
		t.Fatalf("AddReportingEdge: %v", err)
	}

	// Many-to-many Group <-> OrgNode links: g1 links to both org_sub and org_vp; org_sub links to both g1 and g2.
	for _, l := range []collabwire.LinkGroupOrgRequest{
		{GroupID: g1.ID, OrgNodeID: "org_sub", Relation: collabwire.GroupOrgRelationDiscusses},
		{GroupID: g1.ID, OrgNodeID: "org_vp", Relation: collabwire.GroupOrgRelationEscalatesTo},
		{GroupID: g2.ID, OrgNodeID: "org_sub", Relation: collabwire.GroupOrgRelationReviews},
	} {
		if _, err := eng.LinkGroupOrg(ctx, l); err != nil {
			t.Fatalf("LinkGroupOrg(%+v): %v", l, err)
		}
	}

	groupsOfSub, err := eng.GroupsForOrgNode(ctx, "org_sub")
	if err != nil || len(groupsOfSub) != 2 {
		t.Fatalf("expected 2 groups linked to org_sub, got %d (%v)", len(groupsOfSub), err)
	}
	orgsOfG1, err := eng.OrgNodesForGroup(ctx, g1.ID)
	if err != nil || len(orgsOfG1) != 2 {
		t.Fatalf("expected 2 org nodes linked to g1, got %d (%v)", len(orgsOfG1), err)
	}

	// Isolation invariant: p_vp owns parent OrgNode org_vp AND org_vp is linked to private group g1, yet p_vp is NOT a
	// GroupMember of g1 -> CanParticipantReadGroup MUST be false.
	canVPRead, err := eng.CanParticipantReadGroup(ctx, "p_vp", g1.ID)
	if err != nil {
		t.Fatalf("CanParticipantReadGroup(p_vp): %v", err)
	}
	if canVPRead {
		t.Fatal("reporting hierarchy or GroupOrgLink must NEVER grant implicit read access to private groups")
	}
	canCoderRead, err := eng.CanParticipantReadGroup(ctx, "p_coder", g1.ID)
	if err != nil || !canCoderRead {
		t.Fatalf("expected explicit group member p_coder to have read access")
	}

	// OKR invariant: missing current value stays unknown (never coerced to 0); explicit 0.0 is measured.
	obj, err := eng.CreateObjective(ctx, collabwire.CreateObjectiveRequest{
		ID:        "obj_rel",
		OrgNodeID: "org_sub",
		CycleID:   "2026-Q4",
		Title:     "Zero silent WAL corruption",
	})
	if err != nil {
		t.Fatalf("CreateObjective: %v", err)
	}
	krUnknown, err := eng.UpsertKeyResult(ctx, collabwire.UpsertKeyResultRequest{
		ID:          "kr_unmeasured",
		ObjectiveID: obj.ID,
		Title:       "Soak test pass rate",
		Unit:        "percent",
		Current:     nil,
	})
	if err != nil {
		t.Fatalf("UpsertKeyResult(unknown): %v", err)
	}
	if krUnknown.ValueState != collabwire.KRValueStateUnknown || krUnknown.Current != nil {
		t.Fatalf("expected unmeasured KR to stay unknown with nil Current, got %+v", krUnknown)
	}
	zero := 0.0
	krZero, err := eng.UpsertKeyResult(ctx, collabwire.UpsertKeyResultRequest{
		ID:          "kr_zero_corruptions",
		ObjectiveID: obj.ID,
		Title:       "Silent data corruption incidents",
		Unit:        "count",
		Current:     &zero,
		Target:      &zero,
	})
	if err != nil {
		t.Fatalf("UpsertKeyResult(zero): %v", err)
	}
	if krZero.ValueState != collabwire.KRValueStateMeasured || krZero.Current == nil || *krZero.Current != 0.0 {
		t.Fatalf("expected explicit 0.0 KR to be measured, got %+v", krZero)
	}

	// Many-to-many CollabTodoLink queries & blocker deduplication.
	if _, dedup, err := eng.LinkTodo(ctx, collabwire.LinkTodoRequest{
		TodoID:      "todo_101",
		GroupID:     g1.ID,
		OrgNodeID:   "org_sub",
		KeyResultID: krUnknown.ID,
		LeaderID:    "ldr_storage",
		Relation:    collabwire.WorkLinkRelationTracks,
	}); err != nil || dedup {
		t.Fatalf("LinkTodo(tracks): dedup=%v err=%v", dedup, err)
	}
	// Escalate the same blocker_id twice to org_vp -> second call deduplicates cleanly.
	firstEsc, dedup1, err := eng.LinkTodo(ctx, collabwire.LinkTodoRequest{
		TodoID:    "todo_101",
		GroupID:   g1.ID,
		OrgNodeID: "org_vp",
		Relation:  collabwire.WorkLinkRelationEscalatesBlocker,
		BlockerID: "blk_nvme_firmware",
	})
	if err != nil || dedup1 {
		t.Fatalf("first blocker escalation failed: dedup=%v err=%v", dedup1, err)
	}
	secondEsc, dedup2, err := eng.LinkTodo(ctx, collabwire.LinkTodoRequest{
		TodoID:    "todo_102",
		GroupID:   g2.ID,
		OrgNodeID: "org_vp",
		Relation:  collabwire.WorkLinkRelationEscalatesBlocker,
		BlockerID: "blk_nvme_firmware",
	})
	if err != nil || !dedup2 || secondEsc.ID != firstEsc.ID {
		t.Fatalf("expected duplicate blocker escalation to deduplicate to %s, got %+v (dedup=%v, err=%v)",
			firstEsc.ID, secondEsc, dedup2, err)
	}

	byLeader, err := eng.QueryTodoLinks(ctx, collabwire.TodoLinkFilter{LeaderID: "ldr_storage"})
	if err != nil || len(byLeader) != 1 || byLeader[0].TodoID != "todo_101" {
		t.Fatalf("unexpected leader todo links: %+v (%v)", byLeader, err)
	}
	byOrgVP, err := eng.QueryTodoLinks(ctx, collabwire.TodoLinkFilter{
		OrgNodeID: "org_vp",
		Relation:  collabwire.WorkLinkRelationEscalatesBlocker,
	})
	if err != nil || len(byOrgVP) != 1 {
		t.Fatalf("expected 1 deduplicated blocker link on org_vp, got %+v (%v)", byOrgVP, err)
	}
}

func TestCreateObjectiveRejectsDuplicateID(t *testing.T) {
	ctx := context.Background()
	clock := newFakeClock()
	store := collab.NewMemoryStore()
	eng := collab.NewEngine(store, collab.WithClock(clock.Now))

	if _, err := eng.CreateOrgNode(ctx, collabwire.CreateOrgNodeRequest{
		ID:   "org_team",
		Name: "Core Team",
		Kind: collabwire.OrgNodeKindTeam,
	}); err != nil {
		t.Fatalf("CreateOrgNode: %v", err)
	}

	first, err := eng.CreateObjective(ctx, collabwire.CreateObjectiveRequest{
		ID:        "obj_unique_1",
		OrgNodeID: "org_team",
		CycleID:   "2026-Q4",
		Title:     "Original objective title",
	})
	if err != nil {
		t.Fatalf("CreateObjective(first): %v", err)
	}

	if _, err := eng.CreateObjective(ctx, collabwire.CreateObjectiveRequest{
		ID:        "obj_unique_1",
		OrgNodeID: "org_team",
		CycleID:   "2026-Q4",
		Title:     "Conflicting overwrite title",
	}); !errors.Is(err, collab.ErrDuplicateEntity) {
		t.Fatalf("expected ErrDuplicateEntity for duplicate objective ID, got %v", err)
	}

	stored, ok, err := store.GetObjective(ctx, first.ID)
	if err != nil || !ok {
		t.Fatalf("GetObjective(%s): ok=%v err=%v", first.ID, ok, err)
	}
	if stored.Title != "Original objective title" {
		t.Fatalf("duplicate CreateObjective overwrote existing objective: got %q", stored.Title)
	}
}
