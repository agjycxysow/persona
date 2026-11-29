package assistant

import (
	"context"
	"errors"
	"slices"
	"strings"

	"github.com/nwverse/persona/server/internal/db"
	"github.com/nwverse/persona/server/internal/prompts"
)

type todoReadiness struct {
	prerequisites []prompts.SupervisePrerequisite
	after         []string
	active        []db.TodoBlockerRow
	missingPRs    []string
	blockerRound  string
}

type todoStartBlocked struct {
	refs  []string
	after bool
	err   error
}

// recoverApprovedPRBlockers inserts missing rows left by older managers. Recovery
// only inserts, so a queue check cannot undo a resolution or dismissal.
func (s *Service) recoverApprovedPRBlockers(ctx context.Context, todoID string, refs []string) {
	if len(refs) == 0 {
		return
	}
	st := s.todoBlockerDB()
	if st == nil {
		return
	}
	changed := false
	for _, ref := range refs {
		row, err := st.EnsureTodoBlocker(ctx, db.TodoBlockerRow{
			ID: todoBlockerID(todoID, todoBlockerKindExternalPR, ref), TodoID: todoID,
			Kind: todoBlockerKindExternalPR, TargetRef: ref, State: db.TodoBlockerStateActive,
		})
		if err != nil {
			s.logf("task %s: save approved PR prerequisite: %v", todoID, err)
			break
		}
		changed = changed || row != nil
	}
	if changed {
		s.todosChanged(ctx)
	}
}

func (*todoStartBlocked) Error() string { return "task prerequisites are not ready" }

func (s *Service) checkTodoStartReadiness(ctx context.Context, task PlanTask) error {
	todo, _ := s.todoNow(task.TodoID)
	readiness, err := s.taskTodoReadiness(ctx, todo, task)
	if err != nil || !readiness.ready() {
		return &todoStartBlocked{refs: readiness.refs(), after: len(readiness.after) > 0, err: err}
	}
	return nil
}

func (s *Service) readinessPlan(ctx context.Context, todo Todo) (PlanTask, error) {
	if todo.PlanID == "" {
		if store, ok := s.store().(interface {
			TaskPlansQueuedForTodo(context.Context, string) ([]db.TaskPlanRow, error)
		}); ok {
			rows, err := store.TaskPlansQueuedForTodo(ctx, todo.ID)
			if err != nil {
				return PlanTask{}, err
			}
			if len(rows) == 1 {
				for _, task := range planFromRow(rows[0]).Tasks {
					if task.TodoID == todo.ID && task.Queue != nil {
						return task, nil
					}
				}
			}
			return PlanTask{}, nil
		}
		waiting, err := s.queuedTodoTasks(ctx)
		if task := waiting[todo.ID]; task != nil {
			return *task, nil
		}
		return PlanTask{}, err
	}
	plan, index, err := s.currentPlanAssignment(ctx, todo)
	if errors.Is(err, errTaskNotInPlan) {
		return PlanTask{}, nil
	}
	if err != nil {
		return PlanTask{}, err
	}
	if plan.State != planStarted {
		return PlanTask{}, nil
	}
	return plan.Tasks[index], nil
}

func (r todoReadiness) ready() bool {
	return len(r.after) == 0 && len(r.active) == 0 && len(r.missingPRs) == 0
}

func (r todoReadiness) refs() []string {
	refs := slices.Concat(r.after, r.missingPRs)
	for _, row := range r.active {
		refs = append(refs, row.TargetRef)
	}
	return cleanIDs(refs)
}

func (s *Service) taskTodoReadiness(ctx context.Context, todo Todo, task PlanTask) (todoReadiness, error) {
	return s.readTodoReadiness(ctx, todo, task, true)
}

func (s *Service) readTodoReadiness(ctx context.Context, todo Todo, task PlanTask, dispatch bool) (todoReadiness, error) {
	if todo.ID == "" {
		todo.ID, todo.PartOf = task.TodoID, task.PartOf
	}
	var rows []db.TodoBlockerRow
	if st := s.todoBlockerDB(); st != nil && todo.ID != "" {
		var err error
		rows, err = st.ListTodoBlockersByTodo(ctx, todo.ID)
		if err != nil {
			return todoReadiness{}, err
		}
	}
	v2 := s.settings(ctx).todosV2On()
	if dispatch && !v2 && task.RequestGate == "" &&
		(task.Queue == nil || task.Queue.Workspace == nil && task.Queue.Key != blockerWaitQueueKey) &&
		len(task.BlockedByPR) == 0 &&
		!slices.ContainsFunc(rows, isTodoAfterMirror) {
		// Plain legacy after edges remain advisory outside enforced requests and workspace waits.
		todo.After, task.After = nil, nil
	}
	return s.evaluateTodoReadiness(ctx, todo, task, rows, v2)
}

// evaluateTodoReadiness joins the live after graph, any prerequisites kept in an approved plan,
// and persisted blockers. The caller must have successfully read the blocker rows.
func (s *Service) evaluateTodoReadiness(ctx context.Context, todo Todo, task PlanTask, rows []db.TodoBlockerRow, v2 bool) (todoReadiness, error) {
	todo.After = cleanIDs(slices.Concat(todo.After, task.After))
	result, err := s.evaluateTodoAfter(ctx, todo, task, v2)
	if err != nil {
		return todoReadiness{}, err
	}
	knownPRs := make(map[string]bool, len(task.BlockedByPR))
	var last db.TodoBlockerRow
	for _, row := range rows {
		if row.Kind == todoBlockerKindMergeTrain {
			continue
		}
		mirror := isTodoAfterMirror(row)
		enforced := v2 || explicitPRWait(row, task)
		if !mirror && enforced && laterBlockerResolution(row, last) {
			last = row
		}
		if row.Kind == todoBlockerKindExternalPR {
			knownPRs[strings.ToLower(normalizeTodoBlockerPRRef(row.TargetRef))] = true
		}
		if row.State != db.TodoBlockerStateActive || !enforced {
			continue
		}
		// A mirror and its after edge represent the same prerequisite. The live verdict also
		// accounts for reopened prerequisites after a mirror has already been resolved.
		if mirror && !slices.Contains(result.after, row.TargetRef) {
			continue
		}
		result.active = append(result.active, row)
	}
	for _, ref := range task.BlockedByPR {
		if !knownPRs[strings.ToLower(normalizeTodoBlockerPRRef(ref))] {
			result.missingPRs = append(result.missingPRs, ref)
		}
	}
	result.blockerRound = blockerResolutionKey(last)
	return result, nil
}

// Tool-declared PR waits have deterministic IDs. An already approved queue can also
// carry older blocker rows, which are kept until their recorded wait clears.
func explicitPRWait(row db.TodoBlockerRow, task PlanTask) bool {
	return row.Kind == todoBlockerKindExternalPR && (task.Queue != nil || len(task.BlockedByPR) > 0 ||
		row.ID == todoBlockerID(row.TodoID, row.Kind, row.TargetRef))
}

func isTodoAfterMirror(row db.TodoBlockerRow) bool {
	return (row.Kind == todoBlockerKindTodoDone || row.Kind == todoBlockerKindTodoStage) &&
		row.ID == todoBlockerID(row.TodoID, row.Kind, row.TargetRef)
}

func (s *Service) evaluateTodoAfter(ctx context.Context, todo Todo, task PlanTask, v2 bool) (todoReadiness, error) {
	if len(todo.After) == 0 && task.RequestGate == "" {
		return todoReadiness{}, nil
	}
	if task.RequestGate == "" && todo.PartOf != "" && s.hasRequestGate(todo.PartOf) {
		task.RequestGate = todo.PartOf
	}
	if v2 && s.todoAfterCycleReachable(todo) {
		return todoReadiness{after: todo.After}, nil
	}
	var result todoReadiness
	if task.RequestGate != "" {
		task.TodoID = todo.ID
		task.After = todo.After
		result.after = s.requestBlockers(ctx, task)
		if len(result.after) > 0 {
			return result, nil
		}
	}
	requireAccepted := task.RequestGate != "" || v2 && todo.RequireAcceptedAfter
	for _, id := range todo.After {
		if dep, ok := s.todoNow(id); ok {
			p, satisfied, err := s.prerequisiteSatisfied(ctx, dep, requireAccepted, v2)
			if err != nil {
				return todoReadiness{}, err
			}
			if satisfied {
				result.prerequisites = append(result.prerequisites, p)
				continue
			}
		}
		result.after = append(result.after, id)
	}
	return result, nil
}

// The proposed or approved edges override the saved candidate's edges. Reject cycles anywhere reachable from it.
func (s *Service) todoAfterCycleReachable(todo Todo) bool {
	s.todos.mu.RLock()
	defer s.todos.mu.RUnlock()

	visiting := map[string]bool{todo.ID: true}
	visited := make(map[string]bool)
	var walk func(string) bool
	walk = func(id string) bool {
		if visiting[id] {
			return true
		}
		node := s.todos.todos[id]
		if visited[id] || node == nil {
			return false
		}
		visiting[id] = true
		if slices.ContainsFunc(node.After, walk) {
			return true
		}
		delete(visiting, id)
		visited[id] = true
		return false
	}
	return slices.ContainsFunc(todo.After, walk)
}
