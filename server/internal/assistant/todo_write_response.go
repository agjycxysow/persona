package assistant

import (
	"context"
	"time"

	"github.com/nwverse/persona/server/internal/assistantwire"
	"github.com/nwverse/persona/server/internal/wireids"
)

type todoWriteResponse struct {
	Todo              *Todo             `json:"todo,omitempty"`
	OK                bool              `json:"ok,omitempty"`
	Summary           *todoWriteSummary `json:"summary,omitempty"`
	Counts            *todoBoardCounts  `json:"counts,omitempty"`
	BaseCountRevision string            `json:"base_count_revision,omitempty"`
	CountRevision     string            `json:"count_revision,omitempty"`
}

type todoWriteSummary struct {
	TodoID      wireids.TodoID                 `json:"todo_id"`
	Deleted     bool                           `json:"deleted,omitempty"`
	Section     string                         `json:"section,omitempty"`
	View        *assistantwire.TodoSummary     `json:"view,omitempty"`
	PrimaryWait *assistantwire.TodoPrimaryWait `json:"primary_wait,omitempty"`
}

type todoWriteObservation struct {
	cfg    Settings
	now    time.Time
	ids    map[string]bool
	counts todoBoardCounts
	writes uint64
	valid  bool
}

// observeTodoWrite observes the rows whose board contribution a write can change. Moving a child includes both
// parents. Closing a prerequisite includes its direct dependents and their parents. Nothing reads the full board.
func (s *Service) observeTodoWrite(ctx context.Context, id, newParent string, completion bool) *todoWriteObservation {
	cfg, _ := s.settingsLastGood(ctx)
	if !cfg.todosV2On() {
		return nil
	}
	obs := &todoWriteObservation{cfg: cfg, now: s.todoViewNow(), writes: s.trevision.writes.Load()}
	heads := map[string]bool{id: true}
	if newParent != "" {
		heads[newParent] = true
	}
	if completion {
		if st, ok := s.store().(interface {
			TodoBlockerDependents(context.Context, string) ([]string, error)
		}); ok {
			dependents, err := st.TodoBlockerDependents(ctx, id)
			if err != nil {
				return obs
			}
			for _, dep := range dependents {
				heads[dep] = true
			}
		}
	}
	s.todos.mu.RLock()
	obs.ids = s.todosAroundLocked(heads)
	s.todos.mu.RUnlock()
	rows, p, err := s.projectTodoWriteWindow(ctx, obs)
	if err == nil && obs.writes == s.trevision.writes.Load() {
		obs.counts = todoWriteCounts(rows, p)
		obs.valid = true
	}
	return obs
}

func (s *Service) projectTodoWriteWindow(ctx context.Context, obs *todoWriteObservation) ([]listedTodo, todoProjection, error) {
	rows, err := s.collectTodoRows(ctx, false, obs.ids, zoneOf(obs.cfg.Timezone))
	if err != nil {
		return nil, todoProjection{}, err
	}
	p := s.projectTodoRows(ctx, rows, obs.now, s.todoSupersededFor(rows), obs.cfg, true)
	applyTodoProjection(rows, p)
	return rows, p, p.err
}

func (s *Service) todoWriteReply(ctx context.Context, id string, obs *todoWriteObservation, t *Todo) todoWriteResponse {
	out := todoWriteResponse{Todo: t, OK: t == nil}
	if obs == nil {
		return out
	}
	if t == nil {
		out.Summary = &todoWriteSummary{TodoID: wireids.TodoID(id), Deleted: true}
	}
	if obs.ids == nil {
		return out
	}
	writes := s.trevision.writes.Load()
	rows, p, err := s.projectTodoWriteWindow(ctx, obs)
	if err != nil {
		return out
	}
	for _, row := range rows {
		if row.ID == id && t != nil {
			section, _ := classifyBoardSection(row)
			row.View.Rank = 0
			out.Summary = &todoWriteSummary{TodoID: wireids.TodoID(id), Section: section, View: row.View, PrimaryWait: row.PrimaryWait}
			break
		}
	}
	// A raced snapshot still returns the successful write. Clients apply a count delta only to its named base.
	cfg, _ := s.settingsLastGood(ctx)
	if obs.valid && writes == obs.writes+1 && writes == s.trevision.writes.Load() &&
		todoRevisionPrefsOf(cfg) == todoRevisionPrefsOf(obs.cfg) {
		delta := subtractBoardCounts(todoWriteCounts(rows, p), obs.counts)
		out.Counts = &delta
		out.BaseCountRevision = s.todoCountRevision(obs.writes, cfg)
		out.CountRevision = s.todoCountRevision(writes, cfg)
	}
	return out
}

func todoWriteCounts(rows []listedTodo, p todoProjection) todoBoardCounts {
	sections := make(map[string]string, len(rows))
	byID := make(map[string]listedTodo, len(rows))
	for _, row := range rows {
		sections[row.ID], _ = classifyBoardSection(row)
		byID[row.ID] = row
	}
	counted := make(map[string]int, len(boardSectionOrder))
	for _, row := range rows {
		parent, has := byID[row.PartOf]
		if !has || !todoBoardCarried(row, parent, sections[parent.ID]) {
			counted[sections[row.ID]]++
		}
	}
	return boardCountsFromSections(counted, p.counts())
}

func subtractBoardCounts(a, b todoBoardCounts) todoBoardCounts {
	return todoBoardCounts{
		NeedsYou: a.NeedsYou - b.NeedsYou, CanWait: a.CanWait - b.CanWait,
		InProgress: a.InProgress - b.InProgress, PendingReview: a.PendingReview - b.PendingReview,
		Waiting: a.Waiting - b.Waiting, Todo: a.Todo - b.Todo, Someday: a.Someday - b.Someday,
		Done: a.Done - b.Done, Cancelled: a.Cancelled - b.Cancelled, OpenTotal: a.OpenTotal - b.OpenTotal,
	}
}
