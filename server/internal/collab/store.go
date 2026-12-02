package collab

import (
	"cmp"
	"context"
	"encoding/json"
	"fmt"
	"os"
	"path/filepath"
	"slices"
	"strconv"
	"strings"
	"sync"

	"github.com/nwverse/persona/server/internal/collabwire"
	"github.com/nwverse/persona/server/internal/wireids"
)

// Store persists virtual collaboration groups, bounded runs, independent room event logs, and the formal org / OKR
// graph along with their many-to-many links.
type Store interface {
	PutGroup(ctx context.Context, g collabwire.Group) error
	GetGroup(ctx context.Context, id collabwire.GroupID) (collabwire.Group, bool, error)
	ListGroups(ctx context.Context) ([]collabwire.Group, error)

	PutMember(ctx context.Context, m collabwire.GroupMember) error
	GetMember(ctx context.Context, groupID collabwire.GroupID, participantID collabwire.ParticipantID) (collabwire.GroupMember, bool, error)
	ListMembers(ctx context.Context, groupID collabwire.GroupID) ([]collabwire.GroupMember, error)

	PutRun(ctx context.Context, r collabwire.GroupRun) error
	GetRun(ctx context.Context, id collabwire.GroupRunID) (collabwire.GroupRun, bool, error)
	ListRunsByGroup(ctx context.Context, groupID collabwire.GroupID) ([]collabwire.GroupRun, error)

	AppendMessage(ctx context.Context, m collabwire.GroupMessage) (collabwire.GroupMessage, bool, error)
	UpdateMessage(ctx context.Context, m collabwire.GroupMessage) error
	GetMessage(ctx context.Context, groupID collabwire.GroupID, msgID collabwire.GroupMessageID) (collabwire.GroupMessage, bool, error)
	FindMessageByID(ctx context.Context, msgID collabwire.GroupMessageID) (collabwire.GroupMessage, bool, error)
	ListMessages(ctx context.Context, groupID collabwire.GroupID, beforePos, afterPos int64, limit int) ([]collabwire.GroupMessage, bool, bool, error)

	RecordTurnOutcome(ctx context.Context, permit collabwire.TurnPermit, res collabwire.SubmitTurnResult) error
	LookupTurnOutcome(ctx context.Context, runID collabwire.GroupRunID, epoch int, turnID collabwire.GroupTurnID) (collabwire.SubmitTurnResult, bool, error)

	SetReadPosition(ctx context.Context, groupID collabwire.GroupID, participantID collabwire.ParticipantID, position int64) error
	GetReadPosition(ctx context.Context, groupID collabwire.GroupID, participantID collabwire.ParticipantID) (int64, error)

	PutOrgNode(ctx context.Context, n collabwire.OrgNode) error
	GetOrgNode(ctx context.Context, id collabwire.OrgNodeID) (collabwire.OrgNode, bool, error)
	ListOrgNodes(ctx context.Context) ([]collabwire.OrgNode, error)

	PutReportingEdge(ctx context.Context, e collabwire.ReportingEdge) error
	ListReportingEdges(ctx context.Context, cycleID collabwire.OrgCycleID, activeOnly bool) ([]collabwire.ReportingEdge, error)

	PutObjective(ctx context.Context, obj collabwire.Objective) error
	GetObjective(ctx context.Context, id collabwire.ObjectiveID) (collabwire.Objective, bool, error)
	ListObjectives(ctx context.Context, orgNodeID collabwire.OrgNodeID, cycleID collabwire.OrgCycleID) ([]collabwire.Objective, error)

	PutKeyResult(ctx context.Context, kr collabwire.KeyResult) error
	GetKeyResult(ctx context.Context, id collabwire.KeyResultID) (collabwire.KeyResult, bool, error)
	ListKeyResults(ctx context.Context, objectiveID collabwire.ObjectiveID) ([]collabwire.KeyResult, error)

	PutGroupOrgLink(ctx context.Context, link collabwire.GroupOrgLink) error
	ListGroupOrgLinksByGroup(ctx context.Context, groupID collabwire.GroupID) ([]collabwire.GroupOrgLink, error)
	ListGroupOrgLinksByOrgNode(ctx context.Context, orgNodeID collabwire.OrgNodeID) ([]collabwire.GroupOrgLink, error)

	PutTodoLink(ctx context.Context, link collabwire.CollabTodoLink) (collabwire.CollabTodoLink, bool, error)
	ListTodoLinks(ctx context.Context, filter collabwire.TodoLinkFilter) ([]collabwire.CollabTodoLink, error)
}

type persistedSnapshot struct {
	SeqHighWater  uint64                                                                     `json:"seq_high_water,omitempty"`
	Groups        map[collabwire.GroupID]collabwire.Group                                    `json:"groups"`
	Members       map[collabwire.GroupID]map[collabwire.ParticipantID]collabwire.GroupMember `json:"members"`
	Runs          map[collabwire.GroupRunID]collabwire.GroupRun                              `json:"runs"`
	Messages      map[collabwire.GroupID][]collabwire.GroupMessage                           `json:"messages"`
	TurnOutcomes  map[string]collabwire.SubmitTurnResult                                     `json:"turn_outcomes"`
	ReadPositions map[string]int64                                                           `json:"read_positions"`
	OrgNodes      map[collabwire.OrgNodeID]collabwire.OrgNode                                `json:"org_nodes"`
	Edges         map[collabwire.ReportingEdgeID]collabwire.ReportingEdge                    `json:"edges"`
	Objectives    map[collabwire.ObjectiveID]collabwire.Objective                            `json:"objectives"`
	KeyResults    map[collabwire.KeyResultID]collabwire.KeyResult                            `json:"key_results"`
	GroupOrgLinks []collabwire.GroupOrgLink                                                  `json:"group_org_links"`
	TodoLinks     []collabwire.CollabTodoLink                                                `json:"todo_links"`
}

// MemoryStore is a concurrency-safe Store implementation with deep-copied records and optional atomic JSON file
// persistence for crash/restart recovery tests and single-node operation.
type MemoryStore struct {
	mu       sync.RWMutex
	filePath string
	state    persistedSnapshot
}

// NewMemoryStore constructs an empty in-memory Store.
func NewMemoryStore() *MemoryStore {
	return &MemoryStore{
		state: emptySnapshot(),
	}
}

// NewFileStore constructs a Store backed by atomic JSON snapshots at path, loading existing state if present.
func NewFileStore(path string) (*MemoryStore, error) {
	s := &MemoryStore{
		filePath: path,
		state:    emptySnapshot(),
	}
	raw, err := os.ReadFile(path)
	if err != nil {
		if os.IsNotExist(err) {
			return s, nil
		}
		return nil, err
	}
	if len(raw) > 0 {
		if err := json.Unmarshal(raw, &s.state); err != nil {
			return nil, fmt.Errorf("collab: decode store snapshot %s: %w", path, err)
		}
		ensureSnapshotMaps(&s.state)
		s.state.SeqHighWater = scanSnapshotMaxSeq(s.state)
	}
	return s, nil
}

// SeqHighWater returns the highest numeric ID sequence watermark observed in this store.
func (s *MemoryStore) SeqHighWater() uint64 {
	s.mu.RLock()
	defer s.mu.RUnlock()
	return s.state.SeqHighWater
}

func (s *MemoryStore) observeIDLocked(ids ...string) {
	for _, id := range ids {
		if v := parseTrailingSeq(id); v > s.state.SeqHighWater {
			s.state.SeqHighWater = v
		}
	}
}

func parseTrailingSeq(id string) uint64 {
	idx := strings.LastIndexByte(id, '_')
	if idx < 0 || idx+1 >= len(id) {
		return 0
	}
	n, err := strconv.ParseUint(id[idx+1:], 10, 64)
	if err != nil {
		return 0
	}
	return n
}

func scanSnapshotMaxSeq(snap persistedSnapshot) uint64 {
	high := snap.SeqHighWater
	consider := func(id string) {
		if v := parseTrailingSeq(id); v > high {
			high = v
		}
	}
	for id, g := range snap.Groups {
		consider(string(id))
		consider(string(g.ActiveRunID))
	}
	for id, r := range snap.Runs {
		consider(string(id))
		if r.ActiveTurn != nil {
			consider(string(r.ActiveTurn.TurnID))
		}
	}
	for _, log := range snap.Messages {
		for _, m := range log {
			consider(string(m.ID))
			consider(string(m.RunID))
			consider(string(m.TurnID))
			for _, ann := range m.Annotations {
				consider(string(ann.ID))
			}
		}
	}
	for _, res := range snap.TurnOutcomes {
		consider(string(res.Message.ID))
		consider(string(res.Run.ID))
		if res.Run.ActiveTurn != nil {
			consider(string(res.Run.ActiveTurn.TurnID))
		}
		for _, d := range res.RelayDrafts {
			consider(string(d.ID))
		}
	}
	for id := range snap.OrgNodes {
		consider(string(id))
	}
	for id := range snap.Edges {
		consider(string(id))
	}
	for id := range snap.Objectives {
		consider(string(id))
	}
	for id := range snap.KeyResults {
		consider(string(id))
	}
	for _, link := range snap.TodoLinks {
		consider(string(link.ID))
	}
	return high
}

func seedStoreSeq(store Store) uint64 {
	if ss, ok := store.(interface{ SeqHighWater() uint64 }); ok {
		return ss.SeqHighWater()
	}
	ctx := context.Background()
	var high uint64
	consider := func(id string) {
		if v := parseTrailingSeq(id); v > high {
			high = v
		}
	}
	if groups, err := store.ListGroups(ctx); err == nil {
		for _, g := range groups {
			consider(string(g.ID))
			consider(string(g.ActiveRunID))
			if runs, err := store.ListRunsByGroup(ctx, g.ID); err == nil {
				for _, r := range runs {
					consider(string(r.ID))
					if r.ActiveTurn != nil {
						consider(string(r.ActiveTurn.TurnID))
					}
				}
			}
			if msgs, _, _, err := store.ListMessages(ctx, g.ID, 0, 0, 100_000); err == nil {
				for _, m := range msgs {
					consider(string(m.ID))
					consider(string(m.RunID))
					consider(string(m.TurnID))
					for _, ann := range m.Annotations {
						consider(string(ann.ID))
					}
				}
			}
		}
	}
	if nodes, err := store.ListOrgNodes(ctx); err == nil {
		for _, n := range nodes {
			consider(string(n.ID))
		}
	}
	if edges, err := store.ListReportingEdges(ctx, "", false); err == nil {
		for _, e := range edges {
			consider(string(e.ID))
		}
	}
	if objs, err := store.ListObjectives(ctx, "", ""); err == nil {
		for _, o := range objs {
			consider(string(o.ID))
		}
	}
	if krs, err := store.ListKeyResults(ctx, ""); err == nil {
		for _, kr := range krs {
			consider(string(kr.ID))
		}
	}
	if links, err := store.ListTodoLinks(ctx, collabwire.TodoLinkFilter{}); err == nil {
		for _, l := range links {
			consider(string(l.ID))
		}
	}
	return high
}

func emptySnapshot() persistedSnapshot {
	var snap persistedSnapshot
	ensureSnapshotMaps(&snap)
	return snap
}

func ensureSnapshotMaps(snap *persistedSnapshot) {
	if snap.Groups == nil {
		snap.Groups = map[collabwire.GroupID]collabwire.Group{}
	}
	if snap.Members == nil {
		snap.Members = map[collabwire.GroupID]map[collabwire.ParticipantID]collabwire.GroupMember{}
	}
	if snap.Runs == nil {
		snap.Runs = map[collabwire.GroupRunID]collabwire.GroupRun{}
	}
	if snap.Messages == nil {
		snap.Messages = map[collabwire.GroupID][]collabwire.GroupMessage{}
	}
	if snap.TurnOutcomes == nil {
		snap.TurnOutcomes = map[string]collabwire.SubmitTurnResult{}
	}
	if snap.ReadPositions == nil {
		snap.ReadPositions = map[string]int64{}
	}
	if snap.OrgNodes == nil {
		snap.OrgNodes = map[collabwire.OrgNodeID]collabwire.OrgNode{}
	}
	if snap.Edges == nil {
		snap.Edges = map[collabwire.ReportingEdgeID]collabwire.ReportingEdge{}
	}
	if snap.Objectives == nil {
		snap.Objectives = map[collabwire.ObjectiveID]collabwire.Objective{}
	}
	if snap.KeyResults == nil {
		snap.KeyResults = map[collabwire.KeyResultID]collabwire.KeyResult{}
	}
}

func (s *MemoryStore) flushLocked() error {
	if s.filePath == "" {
		return nil
	}
	if err := os.MkdirAll(filepath.Dir(s.filePath), 0o755); err != nil {
		return err
	}
	raw, err := json.Marshal(s.state)
	if err != nil {
		return err
	}
	tmp := s.filePath + ".tmp"
	if err := os.WriteFile(tmp, raw, 0o600); err != nil {
		return err
	}
	return os.Rename(tmp, s.filePath)
}

func cloneViaJSON[T any](v T) T {
	raw, err := json.Marshal(v)
	if err != nil {
		return v
	}
	var out T
	_ = json.Unmarshal(raw, &out)
	return out
}

func turnReceiptKey(runID collabwire.GroupRunID, epoch int, turnID collabwire.GroupTurnID) string {
	return fmt.Sprintf("%s#%d#%s", runID, epoch, turnID)
}

func readPosKey(groupID collabwire.GroupID, participantID collabwire.ParticipantID) string {
	return string(groupID) + "\x00" + string(participantID)
}

func (s *MemoryStore) PutGroup(_ context.Context, g collabwire.Group) error {
	s.mu.Lock()
	defer s.mu.Unlock()
	s.state.Groups[g.ID] = cloneViaJSON(g)
	s.observeIDLocked(string(g.ID), string(g.ActiveRunID))
	return s.flushLocked()
}

func (s *MemoryStore) GetGroup(_ context.Context, id collabwire.GroupID) (collabwire.Group, bool, error) {
	s.mu.RLock()
	defer s.mu.RUnlock()
	g, ok := s.state.Groups[id]
	if !ok {
		return collabwire.Group{}, false, nil
	}
	return cloneViaJSON(g), true, nil
}

func (s *MemoryStore) ListGroups(_ context.Context) ([]collabwire.Group, error) {
	s.mu.RLock()
	defer s.mu.RUnlock()
	out := make([]collabwire.Group, 0, len(s.state.Groups))
	for _, g := range s.state.Groups {
		out = append(out, cloneViaJSON(g))
	}
	slices.SortFunc(out, func(a, b collabwire.Group) int {
		if !a.UpdatedAt.Equal(b.UpdatedAt) {
			if a.UpdatedAt.After(b.UpdatedAt) {
				return -1
			}
			return 1
		}
		return cmp.Compare(string(a.ID), string(b.ID))
	})
	return out, nil
}

func (s *MemoryStore) PutMember(_ context.Context, m collabwire.GroupMember) error {
	s.mu.Lock()
	defer s.mu.Unlock()
	byGroup := s.state.Members[m.GroupID]
	if byGroup == nil {
		byGroup = map[collabwire.ParticipantID]collabwire.GroupMember{}
		s.state.Members[m.GroupID] = byGroup
	}
	byGroup[m.ParticipantID] = cloneViaJSON(m)
	return s.flushLocked()
}

func (s *MemoryStore) GetMember(_ context.Context, groupID collabwire.GroupID, participantID collabwire.ParticipantID) (collabwire.GroupMember, bool, error) {
	s.mu.RLock()
	defer s.mu.RUnlock()
	byGroup := s.state.Members[groupID]
	if byGroup == nil {
		return collabwire.GroupMember{}, false, nil
	}
	m, ok := byGroup[participantID]
	if !ok {
		return collabwire.GroupMember{}, false, nil
	}
	return cloneViaJSON(m), true, nil
}

func (s *MemoryStore) ListMembers(_ context.Context, groupID collabwire.GroupID) ([]collabwire.GroupMember, error) {
	s.mu.RLock()
	defer s.mu.RUnlock()
	byGroup := s.state.Members[groupID]
	out := make([]collabwire.GroupMember, 0, len(byGroup))
	for _, m := range byGroup {
		out = append(out, cloneViaJSON(m))
	}
	slices.SortFunc(out, func(a, b collabwire.GroupMember) int {
		if !a.JoinedAt.Equal(b.JoinedAt) {
			if a.JoinedAt.Before(b.JoinedAt) {
				return -1
			}
			return 1
		}
		return cmp.Compare(string(a.ParticipantID), string(b.ParticipantID))
	})
	return out, nil
}

func (s *MemoryStore) PutRun(_ context.Context, r collabwire.GroupRun) error {
	s.mu.Lock()
	defer s.mu.Unlock()
	s.state.Runs[r.ID] = cloneViaJSON(r)
	s.observeIDLocked(string(r.ID))
	if r.ActiveTurn != nil {
		s.observeIDLocked(string(r.ActiveTurn.TurnID))
	}
	return s.flushLocked()
}

func (s *MemoryStore) GetRun(_ context.Context, id collabwire.GroupRunID) (collabwire.GroupRun, bool, error) {
	s.mu.RLock()
	defer s.mu.RUnlock()
	r, ok := s.state.Runs[id]
	if !ok {
		return collabwire.GroupRun{}, false, nil
	}
	return cloneViaJSON(r), true, nil
}

func (s *MemoryStore) ListRunsByGroup(_ context.Context, groupID collabwire.GroupID) ([]collabwire.GroupRun, error) {
	s.mu.RLock()
	defer s.mu.RUnlock()
	var out []collabwire.GroupRun
	for _, r := range s.state.Runs {
		if r.GroupID == groupID {
			out = append(out, cloneViaJSON(r))
		}
	}
	slices.SortFunc(out, func(a, b collabwire.GroupRun) int {
		if !a.StartedAt.Equal(b.StartedAt) {
			if a.StartedAt.Before(b.StartedAt) {
				return -1
			}
			return 1
		}
		return cmp.Compare(string(a.ID), string(b.ID))
	})
	return out, nil
}

// AppendMessage appends m with a monotonically increasing per-group position, deduplicating by (group_id, client_id)
// when ClientID is non-empty (returning dedupeHit=true and the existing stored message) and rejecting duplicate message IDs.
func (s *MemoryStore) AppendMessage(_ context.Context, m collabwire.GroupMessage) (collabwire.GroupMessage, bool, error) {
	s.mu.Lock()
	defer s.mu.Unlock()
	log := s.state.Messages[m.GroupID]
	if m.ClientID != "" {
		for _, existing := range log {
			if existing.ClientID == m.ClientID {
				return cloneViaJSON(existing), true, nil
			}
		}
	}
	if m.ID != "" {
		for _, groupLog := range s.state.Messages {
			for _, existing := range groupLog {
				if existing.ID == m.ID {
					return collabwire.GroupMessage{}, false, fmt.Errorf("%w: message %s", ErrDuplicateEntity, m.ID)
				}
			}
		}
	}
	nextPos := int64(len(log) + 1)
	if len(log) > 0 && log[len(log)-1].Position >= nextPos {
		nextPos = log[len(log)-1].Position + 1
	}
	m.Position = nextPos
	if m.Revision <= 0 {
		m.Revision = 1
	}
	stored := cloneViaJSON(m)
	s.state.Messages[m.GroupID] = append(log, stored)
	s.observeIDLocked(string(stored.ID), string(stored.RunID), string(stored.TurnID))
	for _, ann := range stored.Annotations {
		s.observeIDLocked(string(ann.ID))
	}
	if g, ok := s.state.Groups[m.GroupID]; ok {
		if m.CreatedAt.After(g.UpdatedAt) {
			g.UpdatedAt = m.CreatedAt
			s.state.Groups[m.GroupID] = g
		}
	}
	if err := s.flushLocked(); err != nil {
		return collabwire.GroupMessage{}, false, err
	}
	return cloneViaJSON(stored), false, nil
}

func (s *MemoryStore) UpdateMessage(_ context.Context, m collabwire.GroupMessage) error {
	s.mu.Lock()
	defer s.mu.Unlock()
	log := s.state.Messages[m.GroupID]
	for i := range log {
		if log[i].ID == m.ID {
			m.Position = log[i].Position
			log[i] = cloneViaJSON(m)
			s.state.Messages[m.GroupID] = log
			s.observeIDLocked(string(m.ID), string(m.RunID), string(m.TurnID))
			for _, ann := range m.Annotations {
				s.observeIDLocked(string(ann.ID))
			}
			return s.flushLocked()
		}
	}
	return ErrNotFound
}

func (s *MemoryStore) GetMessage(_ context.Context, groupID collabwire.GroupID, msgID collabwire.GroupMessageID) (collabwire.GroupMessage, bool, error) {
	s.mu.RLock()
	defer s.mu.RUnlock()
	for _, m := range s.state.Messages[groupID] {
		if m.ID == msgID {
			return cloneViaJSON(m), true, nil
		}
	}
	return collabwire.GroupMessage{}, false, nil
}

func (s *MemoryStore) FindMessageByID(_ context.Context, msgID collabwire.GroupMessageID) (collabwire.GroupMessage, bool, error) {
	s.mu.RLock()
	defer s.mu.RUnlock()
	for _, log := range s.state.Messages {
		for _, m := range log {
			if m.ID == msgID {
				return cloneViaJSON(m), true, nil
			}
		}
	}
	return collabwire.GroupMessage{}, false, nil
}

// ListMessages returns messages in ascending Position order, bounded by beforePos (>0 exclusive), afterPos (>0 exclusive),
// and limit, along with hasOlder and hasNewer pagination flags.
func (s *MemoryStore) ListMessages(_ context.Context, groupID collabwire.GroupID, beforePos, afterPos int64, limit int) ([]collabwire.GroupMessage, bool, bool, error) {
	s.mu.RLock()
	defer s.mu.RUnlock()
	log := s.state.Messages[groupID]
	if len(log) == 0 {
		return []collabwire.GroupMessage{}, false, false, nil
	}
	if limit <= 0 {
		limit = 50
	}
	var filtered []collabwire.GroupMessage
	for _, m := range log {
		if beforePos > 0 && m.Position >= beforePos {
			continue
		}
		if afterPos > 0 && m.Position <= afterPos {
			continue
		}
		filtered = append(filtered, m)
	}
	if len(filtered) == 0 {
		hasOlder := beforePos > 0 && log[0].Position < beforePos
		hasNewer := afterPos > 0 && log[len(log)-1].Position > afterPos
		return []collabwire.GroupMessage{}, hasOlder, hasNewer, nil
	}
	var window []collabwire.GroupMessage
	if afterPos > 0 && beforePos == 0 {
		end := min(len(filtered), limit)
		window = filtered[:end]
	} else {
		start := max(0, len(filtered)-limit)
		window = filtered[start:]
	}
	out := make([]collabwire.GroupMessage, len(window))
	for i, m := range window {
		out[i] = cloneViaJSON(m)
	}
	hasOlder := out[0].Position > log[0].Position
	hasNewer := out[len(out)-1].Position < log[len(log)-1].Position
	return out, hasOlder, hasNewer, nil
}

func (s *MemoryStore) RecordTurnOutcome(_ context.Context, permit collabwire.TurnPermit, res collabwire.SubmitTurnResult) error {
	s.mu.Lock()
	defer s.mu.Unlock()
	s.state.TurnOutcomes[turnReceiptKey(permit.RunID, permit.Epoch, permit.TurnID)] = cloneViaJSON(res)
	s.observeIDLocked(string(permit.RunID), string(permit.TurnID), string(res.Message.ID), string(res.Run.ID))
	if res.Run.ActiveTurn != nil {
		s.observeIDLocked(string(res.Run.ActiveTurn.TurnID))
	}
	for _, d := range res.RelayDrafts {
		s.observeIDLocked(string(d.ID))
	}
	return s.flushLocked()
}

func (s *MemoryStore) LookupTurnOutcome(_ context.Context, runID collabwire.GroupRunID, epoch int, turnID collabwire.GroupTurnID) (collabwire.SubmitTurnResult, bool, error) {
	s.mu.RLock()
	defer s.mu.RUnlock()
	res, ok := s.state.TurnOutcomes[turnReceiptKey(runID, epoch, turnID)]
	if !ok {
		return collabwire.SubmitTurnResult{}, false, nil
	}
	return cloneViaJSON(res), true, nil
}

func (s *MemoryStore) SetReadPosition(_ context.Context, groupID collabwire.GroupID, participantID collabwire.ParticipantID, position int64) error {
	s.mu.Lock()
	defer s.mu.Unlock()
	key := readPosKey(groupID, participantID)
	if position > s.state.ReadPositions[key] {
		s.state.ReadPositions[key] = position
	}
	return s.flushLocked()
}

func (s *MemoryStore) GetReadPosition(_ context.Context, groupID collabwire.GroupID, participantID collabwire.ParticipantID) (int64, error) {
	s.mu.RLock()
	defer s.mu.RUnlock()
	return s.state.ReadPositions[readPosKey(groupID, participantID)], nil
}

func (s *MemoryStore) PutOrgNode(_ context.Context, n collabwire.OrgNode) error {
	s.mu.Lock()
	defer s.mu.Unlock()
	s.state.OrgNodes[n.ID] = cloneViaJSON(n)
	s.observeIDLocked(string(n.ID))
	return s.flushLocked()
}

func (s *MemoryStore) GetOrgNode(_ context.Context, id collabwire.OrgNodeID) (collabwire.OrgNode, bool, error) {
	s.mu.RLock()
	defer s.mu.RUnlock()
	n, ok := s.state.OrgNodes[id]
	if !ok {
		return collabwire.OrgNode{}, false, nil
	}
	return cloneViaJSON(n), true, nil
}

func (s *MemoryStore) ListOrgNodes(_ context.Context) ([]collabwire.OrgNode, error) {
	s.mu.RLock()
	defer s.mu.RUnlock()
	out := make([]collabwire.OrgNode, 0, len(s.state.OrgNodes))
	for _, n := range s.state.OrgNodes {
		out = append(out, cloneViaJSON(n))
	}
	slices.SortFunc(out, func(a, b collabwire.OrgNode) int {
		return cmp.Compare(string(a.ID), string(b.ID))
	})
	return out, nil
}

func (s *MemoryStore) PutReportingEdge(_ context.Context, e collabwire.ReportingEdge) error {
	s.mu.Lock()
	defer s.mu.Unlock()
	s.state.Edges[e.ID] = cloneViaJSON(e)
	s.observeIDLocked(string(e.ID))
	return s.flushLocked()
}

func (s *MemoryStore) ListReportingEdges(_ context.Context, cycleID collabwire.OrgCycleID, activeOnly bool) ([]collabwire.ReportingEdge, error) {
	s.mu.RLock()
	defer s.mu.RUnlock()
	var out []collabwire.ReportingEdge
	for _, e := range s.state.Edges {
		if cycleID != "" && e.CycleID != cycleID {
			continue
		}
		if activeOnly && !e.Active {
			continue
		}
		out = append(out, cloneViaJSON(e))
	}
	slices.SortFunc(out, func(a, b collabwire.ReportingEdge) int {
		if a.Version != b.Version {
			return cmp.Compare(a.Version, b.Version)
		}
		return cmp.Compare(string(a.ID), string(b.ID))
	})
	return out, nil
}

func (s *MemoryStore) PutObjective(_ context.Context, obj collabwire.Objective) error {
	s.mu.Lock()
	defer s.mu.Unlock()
	s.state.Objectives[obj.ID] = cloneViaJSON(obj)
	s.observeIDLocked(string(obj.ID))
	return s.flushLocked()
}

func (s *MemoryStore) GetObjective(_ context.Context, id collabwire.ObjectiveID) (collabwire.Objective, bool, error) {
	s.mu.RLock()
	defer s.mu.RUnlock()
	obj, ok := s.state.Objectives[id]
	if !ok {
		return collabwire.Objective{}, false, nil
	}
	return cloneViaJSON(obj), true, nil
}

func (s *MemoryStore) ListObjectives(_ context.Context, orgNodeID collabwire.OrgNodeID, cycleID collabwire.OrgCycleID) ([]collabwire.Objective, error) {
	s.mu.RLock()
	defer s.mu.RUnlock()
	var out []collabwire.Objective
	for _, obj := range s.state.Objectives {
		if orgNodeID != "" && obj.OrgNodeID != orgNodeID {
			continue
		}
		if cycleID != "" && obj.CycleID != cycleID {
			continue
		}
		out = append(out, cloneViaJSON(obj))
	}
	slices.SortFunc(out, func(a, b collabwire.Objective) int {
		return cmp.Compare(string(a.ID), string(b.ID))
	})
	return out, nil
}

func (s *MemoryStore) PutKeyResult(_ context.Context, kr collabwire.KeyResult) error {
	s.mu.Lock()
	defer s.mu.Unlock()
	s.state.KeyResults[kr.ID] = cloneViaJSON(kr)
	s.observeIDLocked(string(kr.ID))
	return s.flushLocked()
}

func (s *MemoryStore) GetKeyResult(_ context.Context, id collabwire.KeyResultID) (collabwire.KeyResult, bool, error) {
	s.mu.RLock()
	defer s.mu.RUnlock()
	kr, ok := s.state.KeyResults[id]
	if !ok {
		return collabwire.KeyResult{}, false, nil
	}
	return cloneViaJSON(kr), true, nil
}

func (s *MemoryStore) ListKeyResults(_ context.Context, objectiveID collabwire.ObjectiveID) ([]collabwire.KeyResult, error) {
	s.mu.RLock()
	defer s.mu.RUnlock()
	var out []collabwire.KeyResult
	for _, kr := range s.state.KeyResults {
		if objectiveID != "" && kr.ObjectiveID != objectiveID {
			continue
		}
		out = append(out, cloneViaJSON(kr))
	}
	slices.SortFunc(out, func(a, b collabwire.KeyResult) int {
		return cmp.Compare(string(a.ID), string(b.ID))
	})
	return out, nil
}

func (s *MemoryStore) PutGroupOrgLink(_ context.Context, link collabwire.GroupOrgLink) error {
	s.mu.Lock()
	defer s.mu.Unlock()
	for i, existing := range s.state.GroupOrgLinks {
		if existing.GroupID == link.GroupID && existing.OrgNodeID == link.OrgNodeID && existing.Relation == link.Relation {
			s.state.GroupOrgLinks[i] = cloneViaJSON(link)
			return s.flushLocked()
		}
	}
	s.state.GroupOrgLinks = append(s.state.GroupOrgLinks, cloneViaJSON(link))
	return s.flushLocked()
}

func (s *MemoryStore) ListGroupOrgLinksByGroup(_ context.Context, groupID collabwire.GroupID) ([]collabwire.GroupOrgLink, error) {
	s.mu.RLock()
	defer s.mu.RUnlock()
	var out []collabwire.GroupOrgLink
	for _, link := range s.state.GroupOrgLinks {
		if link.GroupID == groupID {
			out = append(out, cloneViaJSON(link))
		}
	}
	slices.SortFunc(out, func(a, b collabwire.GroupOrgLink) int {
		if c := cmp.Compare(string(a.OrgNodeID), string(b.OrgNodeID)); c != 0 {
			return c
		}
		return cmp.Compare(string(a.Relation), string(b.Relation))
	})
	return out, nil
}

func (s *MemoryStore) ListGroupOrgLinksByOrgNode(_ context.Context, orgNodeID collabwire.OrgNodeID) ([]collabwire.GroupOrgLink, error) {
	s.mu.RLock()
	defer s.mu.RUnlock()
	var out []collabwire.GroupOrgLink
	for _, link := range s.state.GroupOrgLinks {
		if link.OrgNodeID == orgNodeID {
			out = append(out, cloneViaJSON(link))
		}
	}
	slices.SortFunc(out, func(a, b collabwire.GroupOrgLink) int {
		if c := cmp.Compare(string(a.GroupID), string(b.GroupID)); c != 0 {
			return c
		}
		return cmp.Compare(string(a.Relation), string(b.Relation))
	})
	return out, nil
}

// PutTodoLink stores a many-to-many link and deduplicates blocker escalations by (org_node_id, blocker_id) (#18605 section 3).
func (s *MemoryStore) PutTodoLink(_ context.Context, link collabwire.CollabTodoLink) (collabwire.CollabTodoLink, bool, error) {
	s.mu.Lock()
	defer s.mu.Unlock()
	for _, existing := range s.state.TodoLinks {
		if existing.ID == link.ID {
			return cloneViaJSON(existing), true, nil
		}
		if link.Relation == collabwire.WorkLinkRelationEscalatesBlocker && link.BlockerID != "" &&
			existing.Relation == collabwire.WorkLinkRelationEscalatesBlocker &&
			existing.OrgNodeID == link.OrgNodeID && existing.BlockerID == link.BlockerID {
			return cloneViaJSON(existing), true, nil
		}
	}
	stored := cloneViaJSON(link)
	s.state.TodoLinks = append(s.state.TodoLinks, stored)
	s.observeIDLocked(string(stored.ID))
	if err := s.flushLocked(); err != nil {
		return collabwire.CollabTodoLink{}, false, err
	}
	return cloneViaJSON(stored), false, nil
}

func (s *MemoryStore) ListTodoLinks(_ context.Context, filter collabwire.TodoLinkFilter) ([]collabwire.CollabTodoLink, error) {
	s.mu.RLock()
	defer s.mu.RUnlock()
	var out []collabwire.CollabTodoLink
	for _, link := range s.state.TodoLinks {
		if filter.TodoID != wireids.TodoID("") && link.TodoID != filter.TodoID {
			continue
		}
		if filter.GroupID != "" && link.GroupID != filter.GroupID {
			continue
		}
		if filter.OrgNodeID != "" && link.OrgNodeID != filter.OrgNodeID {
			continue
		}
		if filter.KeyResultID != "" && link.KeyResultID != filter.KeyResultID {
			continue
		}
		if filter.LeaderID != "" && link.LeaderID != filter.LeaderID {
			continue
		}
		if filter.Relation != "" && link.Relation != filter.Relation {
			continue
		}
		out = append(out, cloneViaJSON(link))
	}
	slices.SortFunc(out, func(a, b collabwire.CollabTodoLink) int {
		return cmp.Compare(string(a.ID), string(b.ID))
	})
	return out, nil
}
