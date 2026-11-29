package assistant

import (
	"context"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"errors"
	"maps"
	"net/http"
	"strings"
	"time"

	"github.com/nwverse/persona/server/internal/apierr"
	"github.com/nwverse/persona/server/internal/assistant/todo/mergetrain"
	"github.com/nwverse/persona/server/internal/db"
)

type mergeTrainTurnWake struct {
	RepoKey       string    `json:"repo_key"`
	PreviousPRURL string    `json:"previous_pr_url"`
	PreviousState string    `json:"previous_state"`
	QueuedAt      time.Time `json:"queued_at,omitzero"`
}

type mergeTrainBlockerCondition struct {
	RepoKey     string `json:"repo_key,omitempty"`
	PRURL       string `json:"pr_url,omitempty"`
	LastHeadOID string `json:"last_head_oid,omitempty"`
}

type mergeTrainTiming struct {
	QueuedAt time.Time `json:"queued_at"`
	LeftAt   time.Time `json:"left_at,omitzero"`
}

type mergeTrainDeparture struct {
	entry mergetrain.Entry
	at    time.Time
	state string
}

func mergeTrainBlockerID(prURL string) string {
	sum := sha256.Sum256([]byte(todoBlockerKindMergeTrain + "\x00" + prURL))
	return "mt_" + hex.EncodeToString(sum[:8])
}

func mergeTrainBlockerPR(row db.TodoBlockerRow, todo Todo) (string, mergeTrainBlockerCondition) {
	var condition mergeTrainBlockerCondition
	_ = json.Unmarshal([]byte(row.ConditionJSON), &condition)
	for _, ref := range []string{condition.PRURL, row.TargetRef} {
		if _, _, prURL, ok := mergetrain.ParsePRURL(ref); ok {
			return prURL, condition
		}
	}

	// Older rows could identify just the repository. Match an unambiguous saved PR.
	repo := mergetrain.NormalizeRepoKey(firstNonEmpty(condition.RepoKey, row.TargetRef))
	var pr string
	for _, ref := range append([]string{todo.PRURL}, todo.PRs...) {
		key, _, url, ok := mergetrain.ParsePRURL(ref)
		if !ok || key != repo {
			continue
		}
		if pr != "" && pr != url {
			return "", condition
		}
		pr = url
	}
	return pr, condition
}

// noteMergeTrainObservation stores FIFO membership alongside the PR observation in the same stage write.
// Polls for the same open round or terminal state keep the original times.
func (st *todoStage) noteMergeTrainObservation(status TodoPRStatus, previous *TodoPRStatus, now time.Time) {
	_, _, prURL, ok := mergetrain.ParsePRURL(status.URL)
	if !ok {
		return
	}
	timing := st.MergeTrain[prURL]
	switch status.State {
	case "open":
		if !timing.QueuedAt.IsZero() && timing.LeftAt.IsZero() {
			return
		}
		timing = mergeTrainTiming{QueuedAt: now}
		if previous != nil && previous.State == "open" && !previous.CheckedAt.IsZero() {
			timing.QueuedAt = previous.CheckedAt
		}
	case "merged", "closed":
		if timing.QueuedAt.IsZero() && previous != nil && previous.State == "open" {
			timing.QueuedAt = previous.CheckedAt
		}
		if timing.QueuedAt.IsZero() || !timing.LeftAt.IsZero() {
			return
		}
		timing.LeftAt = now
	default:
		return
	}
	st.MergeTrain = maps.Clone(st.MergeTrain)
	if st.MergeTrain == nil {
		st.MergeTrain = make(map[string]mergeTrainTiming)
	}
	st.MergeTrain[prURL] = timing
}

func (st *todoStage) pruneMergeTrain() {
	if len(st.MergeTrain) == 0 {
		return
	}
	kept := make(map[string]bool, len(st.PRs)+1)
	for _, ref := range append([]string{st.PR}, st.PRs...) {
		if _, _, url, ok := mergetrain.ParsePRURL(ref); ok {
			kept[url] = true
		}
	}
	st.MergeTrain = maps.Clone(st.MergeTrain)
	maps.DeleteFunc(st.MergeTrain, func(url string, _ mergeTrainTiming) bool { return !kept[url] })
}

func (s *Service) readMergeTrain(ctx context.Context) (mergetrain.Snapshot, []mergeTrainDeparture, error) {
	if !s.settings(ctx).todosV2On() {
		return mergetrain.Snapshot{}, nil, nil
	}
	if _, err := s.loadTodoInventory(ctx); err != nil {
		return mergetrain.Snapshot{}, nil, err
	}

	rowsByTask := make(map[string][]db.TodoBlockerRow)
	if st, ok := s.store().(interface {
		ListMergeTrainBlockers(context.Context) ([]db.TodoBlockerRow, error)
	}); ok {
		rows, err := st.ListMergeTrainBlockers(ctx)
		if err != nil {
			return mergetrain.Snapshot{}, nil, err
		}
		for _, row := range rows {
			rowsByTask[row.TodoID] = append(rowsByTask[row.TodoID], row)
		}
	}

	s.todos.mu.RLock()
	var todos []Todo
	for id, todo := range s.todos.todos {
		if !todo.Cancelled() && (len(todo.mergeTrain) > 0 || len(rowsByTask[id]) > 0 ||
			todo.DoneAt == nil && (todo.PRStatus != nil || len(todo.OtherPRs) > 0)) {
			todos = append(todos, copyTodoLocked(todo))
		}
	}
	s.todos.mu.RUnlock()

	exclusions, err := s.mergeTrainPRExclusions(ctx, todos)
	if err != nil {
		return mergetrain.Snapshot{}, nil, err
	}
	var entries []mergetrain.Entry
	var departures []mergeTrainDeparture
	for _, todo := range todos {
		live, left := mergeTrainTaskEntries(todo, rowsByTask[todo.ID], exclusions[todo.ID])
		entries = append(entries, live...)
		departures = append(departures, left...)
	}
	return mergetrain.Project(entries), departures, nil
}

func (s *Service) mergeTrainPRExclusions(ctx context.Context, todos []Todo) (map[string]map[string]bool, error) {
	out := make(map[string]map[string]bool)
	if len(todos) == 0 {
		return out, nil
	}
	if batch, ok := s.store().(todoRepositoryBatchStore); ok {
		ids := make([]string, 0, len(todos))
		for _, t := range todos {
			ids = append(ids, t.ID)
		}
		bindings, err := batch.ListTodoRepositories(ctx, ids)
		if err != nil {
			return nil, err
		}
		for id, rows := range bindings {
			out[id] = nonDeliveryPRKeys(rows)
		}
		return out, nil
	}
	if _, ok := s.store().(todoRepositoryStore); ok {
		for _, t := range todos {
			rows, err := s.todoRepositoryBindings(ctx, t.ID)
			if err != nil {
				return nil, err
			}
			out[t.ID] = nonDeliveryPRKeys(rows)
		}
	}
	return out, nil
}

func mergeTrainTaskEntries(todo Todo, rows []db.TodoBlockerRow, excluded map[string]bool) ([]mergetrain.Entry, []mergeTrainDeparture) {
	observed := make(map[string]TodoPRStatus)
	for _, status := range todo.OtherPRs {
		if _, _, pr, ok := mergetrain.ParsePRURL(status.URL); ok {
			observed[pr] = status
		}
	}
	if todo.PRStatus != nil {
		if _, _, pr, ok := mergetrain.ParsePRURL(todo.PRStatus.URL); ok {
			observed[pr] = *todo.PRStatus
		}
	}

	firstBlocker := make(map[string]time.Time)
	dismissals := make(map[string]time.Time)
	for _, row := range rows {
		pr, condition := mergeTrainBlockerPR(row, todo)
		if pr == "" {
			continue
		}
		if old := firstBlocker[pr]; old.IsZero() || row.CreatedAt.Before(old) {
			firstBlocker[pr] = row.CreatedAt
		}
		status, seen := observed[pr]
		if !seen && row.State == db.TodoBlockerStateActive {
			observed[pr] = TodoPRStatus{URL: pr, State: "open", HeadOID: condition.LastHeadOID}
		}
		sameHead := !seen || condition.LastHeadOID == status.HeadOID || status.State != "open" && status.HeadOID == ""
		if row.State == db.TodoBlockerStateCancelled && sameHead {
			if !seen {
				observed[pr] = TodoPRStatus{URL: pr, State: "open", HeadOID: condition.LastHeadOID}
			}
			if row.ResolvedAt != nil && row.ResolvedAt.After(dismissals[pr]) {
				dismissals[pr] = *row.ResolvedAt
			}
		}
	}

	var live []mergetrain.Entry
	var left []mergeTrainDeparture
	for pr, status := range observed {
		if excluded[normalizePRKey(pr)] {
			continue
		}
		repo, number, _, _ := mergetrain.ParsePRURL(pr)
		timing := todo.mergeTrain[pr]
		if timing.QueuedAt.IsZero() {
			timing.QueuedAt = firstBlocker[pr]
			if timing.QueuedAt.IsZero() && status.State == "open" {
				timing.QueuedAt = status.CheckedAt
				if timing.QueuedAt.IsZero() {
					timing.QueuedAt = todo.CreatedAt
				}
			}
		}
		if timing.QueuedAt.IsZero() {
			continue // A terminal PR first observed after it left never held the queue.
		}
		entry := mergetrain.Entry{TodoID: todo.ID, RepoKey: repo, PRNumber: number, PRURL: pr, QueuedAt: timing.QueuedAt,
			Approved:    strings.EqualFold(status.Review, "approved") && !status.Draft,
			ChecksGreen: strings.EqualFold(status.Checks, "success") && !status.Draft && !status.Conflicts}
		if at := dismissals[pr]; !at.IsZero() && !at.Before(timing.QueuedAt) &&
			(timing.LeftAt.IsZero() || at.Before(timing.LeftAt)) {
			left = append(left, mergeTrainDeparture{entry: entry, at: at, state: "dismissed"})
			continue
		}
		switch status.State {
		case "open":
			if todo.DoneAt == nil {
				live = append(live, entry)
			}
		case "merged", "closed":
			at := timing.LeftAt
			if at.IsZero() {
				at = status.CheckedAt
			}
			left = append(left, mergeTrainDeparture{entry: entry, at: at, state: status.State})
		}
	}
	return live, left
}

func (s *Service) mergeTrainHeadForWake(ctx context.Context, g superviseSignal) (mergetrain.Entry, bool, error) {
	if g.MergeTrainTurn == nil {
		return mergetrain.Entry{}, false, nil
	}
	snap, _, err := s.readMergeTrain(ctx)
	if err != nil {
		return mergetrain.Entry{}, false, err
	}
	head, ok := snap.Head(g.MergeTrainTurn.RepoKey)
	_, _, prURL, _ := mergetrain.ParsePRURL(g.PRURL)
	round := g.MergeTrainTurn.QueuedAt
	return head, ok && head.PRURL == prURL && head.TodoID == g.Todo && (round.IsZero() || round.Equal(head.QueuedAt)), nil
}

// publishMergeTrainTurns is shared by merge, close, dismissal and recovery. A departure can promote
// only a PR already queued behind it. The head's membership is the stable deduplication key.
func (s *Service) publishMergeTrainTurns(ctx context.Context) {
	snap, departed, err := s.readMergeTrain(ctx)
	if err != nil {
		s.logf("merge train: read queue for wakeups: %v", err)
		return
	}
	byRepo := make(map[string][]mergeTrainDeparture)
	for _, d := range departed {
		byRepo[d.entry.RepoKey] = append(byRepo[d.entry.RepoKey], d)
	}
	cfg := s.settings(ctx)
	for _, repo := range snap.Repos {
		head := *repo.Head
		var previous mergeTrainDeparture
		for _, d := range byRepo[repo.RepoKey] {
			if d.entry.PRURL != head.PRURL && d.entry.Before(head) && !d.at.Before(head.QueuedAt) &&
				(d.at.After(previous.at) || d.at.Equal(previous.at) && previous.entry.Before(d.entry)) {
				previous = d
			}
		}
		if previous.at.IsZero() {
			continue
		}
		if todo, ok := s.todoNow(head.TodoID); ok && todo.DoneAt == nil && !todo.Cancelled() {
			s.signal(superviseSignal{Todo: todo.ID, Kind: sigMergeTrainTurn, PRURL: head.PRURL,
				Key: head.PRURL + "@" + head.QueuedAt.UTC().Format(time.RFC3339Nano),
				To:  s.todoReadySupervisor(ctx, cfg, todo),
				MergeTrainTurn: &mergeTrainTurnWake{RepoKey: repo.RepoKey, PreviousPRURL: previous.entry.PRURL,
					PreviousState: previous.state, QueuedAt: head.QueuedAt}})
		}
	}
}

// onPRStatusMergeTrain retains actual conflict evidence. The queue's membership and order come
// from saved observations and blocker edges. Conflict handling belongs to the notified supervisor.
func (s *Service) onPRStatusMergeTrain(ctx context.Context, todo Todo, status TodoPRStatus, departed bool) {
	if !s.settings(ctx).todosV2On() {
		return
	}
	repo, _, pr, ok := mergetrain.ParsePRURL(status.URL)
	if !ok || todo.ID == "" || status.State != "open" && status.State != "merged" && status.State != "closed" {
		return
	}
	s.blockerReconcile.mu.Lock()
	if now, found := s.todoNow(todo.ID); found {
		if latest, known := todoObservedPRState(now, status.URL); known && (status.CheckedAt.Before(latest.CheckedAt) ||
			latest.State == "merged" && status.State != "merged") {
			s.blockerReconcile.mu.Unlock()
			return
		}
	}
	write, err := s.storeMergeTrainObservation(ctx, todo.ID, repo, pr, status)
	s.blockerReconcile.mu.Unlock()
	if err != nil {
		s.logf("merge train: persist observation of %s: %v", pr, err)
	}
	if write.changed {
		s.todosChanged(ctx)
	}
	for _, row := range write.resolved {
		ready, err := s.blockerUnblockStillHolds(ctx, superviseSignal{Todo: row.TodoID, Key: blockerResolutionKey(row)})
		if ready || err != nil {
			s.emitTodoBlockerWake(ctx, todoBlockerWake{last: row})
		}
	}
	if len(write.resolved) > 0 {
		s.sweepAdmissionQueue(ctx)
	}
	if departed || len(write.resolved) > 0 && (status.State == "merged" || status.State == "closed") {
		s.publishMergeTrainTurns(ctx)
	}
}

type mergeTrainObservationWrite struct {
	changed  bool
	resolved []db.TodoBlockerRow
}

func (s *Service) storeMergeTrainObservation(ctx context.Context, todoID, repoKey, prURL string, status TodoPRStatus) (mergeTrainObservationWrite, error) {
	st := s.todoBlockerDB()
	if st == nil {
		return mergeTrainObservationWrite{}, nil
	}
	rows, err := st.ListMergeTrainPRBlockers(ctx, prURL, repoKey)
	if err != nil {
		return mergeTrainObservationWrite{}, err
	}
	conflict := status.State == "open" && status.Conflicts
	now := time.Now().UTC()
	hasActive, dismissed := false, false
	var result mergeTrainObservationWrite
	var writeErr error
	for _, row := range rows {
		owner, _ := s.todoNow(row.TodoID)
		storedPR, condition := mergeTrainBlockerPR(row, owner)
		if storedPR != prURL {
			continue
		}
		if row.State != db.TodoBlockerStateActive {
			dismissed = dismissed || row.State == db.TodoBlockerStateCancelled && condition.LastHeadOID == status.HeadOID &&
				!row.UpdatedAt.Before(owner.mergeTrain[prURL].QueuedAt)
			continue
		}
		if !conflict {
			saved, err := st.ResolveTodoBlocker(ctx, row.ID, now)
			writeErr = errors.Join(writeErr, err)
			if saved != nil {
				result.changed = true
				result.resolved = append(result.resolved, *saved)
			}
			continue
		}
		hasActive = true
		if condition.LastHeadOID != status.HeadOID {
			condition.LastHeadOID = status.HeadOID
			data, err := json.Marshal(condition)
			if err != nil {
				return result, err
			}
			saved, err := st.UpdateActiveTodoBlockerCondition(ctx, row.ID, string(data), now)
			writeErr = errors.Join(writeErr, err)
			result.changed = result.changed || saved != nil
		}
	}
	if conflict && !hasActive && !dismissed {
		data, err := json.Marshal(mergeTrainBlockerCondition{RepoKey: repoKey, PRURL: prURL, LastHeadOID: status.HeadOID})
		if err != nil {
			return result, err
		}
		saved, err := st.UpsertTodoBlocker(ctx, db.TodoBlockerRow{
			ID: mergeTrainBlockerID(prURL), TodoID: todoID, Kind: todoBlockerKindMergeTrain,
			TargetRef: prURL, ConditionJSON: string(data), State: db.TodoBlockerStateActive,
			CreatedAt: now, UpdatedAt: now,
		})
		writeErr = errors.Join(writeErr, err)
		result.changed = result.changed || saved != nil
	}
	return result, writeErr
}

type mergeTrainQueueItemView struct {
	TodoID   string `json:"todo_id"`
	PRNumber int    `json:"pr_number,omitempty"`
	PRURL    string `json:"pr_url,omitempty"`
	State    string `json:"state"`
	Policy   string `json:"policy"`
	Approved bool   `json:"approved"`
	Position int    `json:"position"`
}

type mergeTrainRepoQueueView struct {
	RepoKey string                    `json:"repo_key"`
	Head    *mergeTrainQueueItemView  `json:"head,omitempty"`
	Queue   []mergeTrainQueueItemView `json:"queue"`
}

type mergeTrainTodoBadgeView struct {
	RepoKey    string `json:"repo_key"`
	Position   int    `json:"position"`
	AheadPRURL string `json:"ahead_pr_url,omitempty"`
	State      string `json:"state"`
}

type mergeTrainSnapshotResponse struct {
	Repos  []mergeTrainRepoQueueView          `json:"repos"`
	ByTodo map[string]mergeTrainTodoBadgeView `json:"by_todo"`
}

func mergeTrainItemView(e mergetrain.Entry, pos int) mergeTrainQueueItemView {
	policy := "human_review_required"
	if e.Approved {
		policy = "auto_merge" // Legacy snapshot label for a PR with an approved review.
	}
	return mergeTrainQueueItemView{
		TodoID:   e.TodoID,
		PRNumber: e.PRNumber,
		PRURL:    e.PRURL,
		State:    string(e.State),
		Policy:   policy,
		Approved: e.Approved,
		Position: pos,
	}
}

func buildMergeTrainSnapshotResponse(snap mergetrain.Snapshot, hidden map[string]bool) mergeTrainSnapshotResponse {
	resp := mergeTrainSnapshotResponse{
		Repos:  make([]mergeTrainRepoQueueView, 0, len(snap.Repos)),
		ByTodo: make(map[string]mergeTrainTodoBadgeView),
	}
	addBadge := func(todoID string, next mergeTrainTodoBadgeView) {
		current, exists := resp.ByTodo[todoID]
		if !exists || next.Position < current.Position {
			resp.ByTodo[todoID] = next
		}
	}
	for _, rs := range snap.Repos {
		rv := mergeTrainRepoQueueView{
			RepoKey: rs.RepoKey,
			Queue:   make([]mergeTrainQueueItemView, 0, len(rs.Queue)),
		}
		if rs.Head != nil && !hidden[rs.Head.TodoID] {
			item := mergeTrainItemView(*rs.Head, 1)
			rv.Head = &item
			addBadge(rs.Head.TodoID, mergeTrainTodoBadgeView{
				RepoKey:  rs.RepoKey,
				Position: 1,
				State:    string(rs.Head.State),
			})
		}
		basePos := 1
		if rs.Head != nil {
			basePos = 2
		}
		for i, e := range rs.Queue {
			if hidden[e.TodoID] {
				continue
			}
			pos := basePos + i
			aheadURL := ""
			if i == 0 {
				if rs.Head != nil && !hidden[rs.Head.TodoID] {
					aheadURL = rs.Head.PRURL
				}
			} else if !hidden[rs.Queue[i-1].TodoID] {
				aheadURL = rs.Queue[i-1].PRURL
			}
			rv.Queue = append(rv.Queue, mergeTrainItemView(e, pos))
			addBadge(e.TodoID, mergeTrainTodoBadgeView{
				RepoKey:    rs.RepoKey,
				Position:   pos,
				AheadPRURL: aheadURL,
				State:      string(e.State),
			})
		}
		if rv.Head != nil || len(rv.Queue) > 0 {
			resp.Repos = append(resp.Repos, rv)
		}
	}
	return resp
}

// todoMergeTrainRoutes registers read-only merge-train queue visibility endpoints strictly gated under todos_v2=true (#16432).
func (s *Service) todoMergeTrainRoutes() {
	s.handle("GET /api/v1/todos/mergetrain", func(w http.ResponseWriter, r *http.Request) {
		ctx := r.Context()
		if !s.settings(ctx).todosV2On() {
			apierr.Write(w, http.StatusConflict, errors.New("merge train queue requires todos_v2 to be enabled"))
			return
		}
		snap, _, err := s.readMergeTrain(ctx)
		if err != nil {
			apierr.Write(w, http.StatusServiceUnavailable, err)
			return
		}
		var hidden map[string]bool
		if r.Header.Get(RoleHeader) == roleExtension {
			if err := s.ensureTodosLoaded(ctx); err != nil {
				apierr.Write(w, http.StatusServiceUnavailable, errTodosUnavailable)
				return
			}
			var ids []string
			for _, rs := range snap.Repos {
				if rs.Head != nil {
					ids = append(ids, rs.Head.TodoID)
				}
				for _, e := range rs.Queue {
					ids = append(ids, e.TodoID)
				}
			}
			if len(ids) > 0 {
				hidden = s.todosHidden(ctx, ids, nil)
			}
		}
		apierr.WriteJSON(w, buildMergeTrainSnapshotResponse(snap, hidden))
	})
}
