package collabwire

import (
	"slices"

	"github.com/nwverse/persona/server/internal/wireids"
)

// Group aliases CollabGroup so callers in server packages can refer to collabwire.Group while keeping the global
// schema/wire definition name CollabGroup distinct from configuration.Group.
type Group = CollabGroup

// First-party Messages tab source identifiers for multi-agent group collaboration (#18109, #18605).
const (
	MessagingSourceID    = "collab"
	MessagingExtensionID = "collab"
	MessagingSourceName  = "Collab"
)

// Default causal, convergence, and wall-clock guardrails for RunPolicy (#18605 section 2).
const (
	DefaultMaxAutoHandoffs     = 4
	DefaultMaxPingPongPerPair  = 2
	DefaultMaxRounds           = 3
	DefaultMaxNoEvidenceRounds = 2
	DefaultMaxWallClockMs      = int64(300_000)
)

// NormalizedPolicy returns a copy of p with safe Phase 1 defaults filled in for unset zero bounds.
func NormalizedPolicy(p RunPolicy) RunPolicy {
	out := p
	if out.Mode == "" {
		out.Mode = RunPolicyModeLinear
	}
	if out.MaxAutoHandoffs <= 0 {
		out.MaxAutoHandoffs = DefaultMaxAutoHandoffs
	}
	if out.MaxPingPongPerPair <= 0 {
		out.MaxPingPongPerPair = DefaultMaxPingPongPerPair
	}
	if out.MaxRounds <= 0 {
		out.MaxRounds = DefaultMaxRounds
	}
	if out.MaxNoEvidenceRounds <= 0 {
		out.MaxNoEvidenceRounds = DefaultMaxNoEvidenceRounds
	}
	if out.MaxWallClockMs <= 0 {
		out.MaxWallClockMs = DefaultMaxWallClockMs
	}
	if len(p.ParticipantOrder) > 0 {
		out.ParticipantOrder = slices.Clone(p.ParticipantOrder)
	}
	return out
}

// PermitMatches reports whether candidate matches every single-turn authorization token field of active
// (group_id + run_id + epoch + turn_id + speaker_id).
func PermitMatches(active, candidate TurnPermit) bool {
	return active.GroupID != "" &&
		active.GroupID == candidate.GroupID &&
		active.RunID == candidate.RunID &&
		active.Epoch == candidate.Epoch &&
		active.TurnID == candidate.TurnID &&
		active.SpeakerID == candidate.SpeakerID
}

// HasBindingCapability reports whether b negotiated capability cap.
func HasBindingCapability(b ParticipantBinding, cap BindingCapability) bool {
	return slices.Contains(b.Capabilities, cap)
}

// ActiveReactionsForRevision returns reactions pinned to m's current revision. Reactions on earlier revisions never
// migrate across substantive edits (#18605 section 2.2).
func ActiveReactionsForRevision(m GroupMessage) []MessageReaction {
	var out []MessageReaction
	for _, r := range m.Reactions {
		if r.TargetRevision == m.Revision {
			out = append(out, r)
		}
	}
	return out
}

// ActiveAnnotationsForRevision returns inline annotations anchored to m's current revision.
func ActiveAnnotationsForRevision(m GroupMessage) []MessageAnnotation {
	var out []MessageAnnotation
	for _, a := range m.Annotations {
		if a.TargetRevision == m.Revision {
			out = append(out, a)
		}
	}
	return out
}

// CreateGroupRequest creates a new collaboration group in the collab store.
type CreateGroupRequest struct {
	ID            GroupID
	Name          string
	Topic         string
	Visibility    GroupVisibility
	Pinned        bool
	Muted         bool
	DefaultPolicy RunPolicy
}

// AddMemberRequest registers or updates a participant in a collaboration group.
type AddMemberRequest struct {
	GroupID       GroupID
	ParticipantID ParticipantID
	DisplayName   string
	Avatar        string
	Kind          ParticipantKind
	Role          GroupMemberRole
	Binding       ParticipantBinding
}

// PostMessageRequest submits a human/owner or system message into a group.
type PostMessageRequest struct {
	GroupID      GroupID
	SenderID     ParticipantID
	Text         string
	Mentions     []ParticipantID
	ReplyTo      GroupMessageID
	EvidenceRefs []string
	ClientID     wireids.ClientMsgID
}

// PostMessageResult reports the stored message and any run state or relay drafts created by the message.
type PostMessageResult struct {
	Message     GroupMessage
	Run         *GroupRun
	RelayDrafts []GroupMessage
	DedupeHit   bool
}

// StartRoundtableRequest initializes a chaired roundtable run in draft_agenda or confirmed state.
type StartRoundtableRequest struct {
	GroupID       GroupID
	Topic         string
	Agenda        []string
	Policy        RunPolicy
	AutoConfirm   bool
	InitiatedByID ParticipantID
}

// SubmitTurnRequest submits a bounded agent or participant turn under a single-turn TurnPermit.
type SubmitTurnRequest struct {
	Permit       TurnPermit
	Text         string
	Mentions     []ParticipantID
	ReplyTo      GroupMessageID
	EvidenceRefs []string
	ClientID     wireids.ClientMsgID
}

// SubmitTurnResult reports the recorded message, updated run state, and whether a stale post-takeover reply was quarantined.
type SubmitTurnResult struct {
	Message     GroupMessage
	Run         GroupRun
	RelayDrafts []GroupMessage
	Quarantined bool
	DedupeHit   bool
}

// ChairDecisionRequest drives roundtable chair evaluation after statements / feedback_window.
type ChairDecisionRequest struct {
	GroupID               GroupID
	RunID                 GroupRunID
	ChairID               ParticipantID
	Converged             bool
	Summary               string
	NextSpeakerOrder      []ParticipantID
	RequiresOwnerDecision bool
	LinkedTodoIDs         []wireids.TodoID
	DecisionCardRef       string
}

// EditMessageRequest performs an in-place edit on a group message, advancing revision on substantive text changes.
type EditMessageRequest struct {
	GroupID   GroupID
	MessageID GroupMessageID
	ActorID   ParticipantID
	NewText   string
}

// ToggleReactionRequest pins or removes a reaction on a message's current revision.
type ToggleReactionRequest struct {
	GroupID   GroupID
	MessageID GroupMessageID
	ActorID   ParticipantID
	Key       string
	Remove    bool
}

// AddAnnotationRequest attaches a revision-anchored inline annotation to a message.
type AddAnnotationRequest struct {
	GroupID        GroupID
	MessageID      GroupMessageID
	ActorID        ParticipantID
	Kind           AnnotationKind
	TargetRevision int
	BlockID        MessageBlockID
	QuoteHash      string
	Text           string
}

// CreateOrgNodeRequest creates a formal organizational or direction node.
type CreateOrgNodeRequest struct {
	ID                 OrgNodeID
	Name               string
	Kind               OrgNodeKind
	OwnerParticipantID ParticipantID
	LeaderID           LeaderID
	Description        string
}

// AddReportingEdgeRequest creates a reporting or dotted_collab edge between two OrgNodes in a planning cycle.
type AddReportingEdgeRequest struct {
	ID           ReportingEdgeID
	ChildNodeID  OrgNodeID
	ParentNodeID OrgNodeID
	Kind         OrgEdgeKind
	CycleID      OrgCycleID
}

// ReassignParentRequest atomically moves child_node_id to a new administrative parent_node_id in cycle_id.
type ReassignParentRequest struct {
	NewEdgeID    ReportingEdgeID
	ChildNodeID  OrgNodeID
	ParentNodeID OrgNodeID
	CycleID      OrgCycleID
}

// CreateObjectiveRequest creates an OKR Objective owned by an OrgNode.
type CreateObjectiveRequest struct {
	ID                ObjectiveID
	OrgNodeID         OrgNodeID
	CycleID           OrgCycleID
	Title             string
	ParentObjectiveID ObjectiveID
	Status            OKRStatus
}

// UpsertKeyResultRequest creates or updates a KeyResult, preserving unknown when Current is nil.
type UpsertKeyResultRequest struct {
	ID            KeyResultID
	ObjectiveID   ObjectiveID
	Title         string
	Unit          string
	Baseline      *float64
	Current       *float64
	Target        *float64
	ConfidenceBps int
	EvidenceRefs  []string
}

// LinkGroupOrgRequest associates a virtual collaboration Group and an OrgNode (many-to-many).
type LinkGroupOrgRequest struct {
	GroupID   GroupID
	OrgNodeID OrgNodeID
	Relation  GroupOrgRelation
}

// LinkTodoRequest creates a many-to-many work link between a Persona todo and collaboration/org/OKR entities.
type LinkTodoRequest struct {
	ID          WorkLinkID
	TodoID      wireids.TodoID
	GroupID     GroupID
	OrgNodeID   OrgNodeID
	KeyResultID KeyResultID
	LeaderID    LeaderID
	Relation    WorkLinkRelation
	BlockerID   CollabBlockerID
}

// TodoLinkFilter queries CollabTodoLink associations across dimensions.
type TodoLinkFilter struct {
	TodoID      wireids.TodoID
	GroupID     GroupID
	OrgNodeID   OrgNodeID
	KeyResultID KeyResultID
	LeaderID    LeaderID
	Relation    WorkLinkRelation
}
