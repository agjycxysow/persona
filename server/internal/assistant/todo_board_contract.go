package assistant

import (
	"cmp"
	"context"
	"net/url"
	"slices"
	"strings"
	"time"

	"github.com/nwverse/persona/server/internal/assistant/repository"
	"github.com/nwverse/persona/server/internal/assistant/todo/mergetrain"
	"github.com/nwverse/persona/server/internal/assistant/todo/projection"
	"github.com/nwverse/persona/server/internal/assistantwire"
	"github.com/nwverse/persona/server/internal/wireids"
)

func todoPrimaryWait(wait *assistantwire.TodoWait, blocker assistantwire.TodoBlockerID, repos []repository.TaskRepository) *assistantwire.TodoPrimaryWait {
	if wait == nil {
		return nil
	}
	w := &assistantwire.TodoPrimaryWait{TodoWait: *wait, TargetKind: assistantwire.TodoWaitTargetExternal}
	if blocker != "" {
		w.BlockerID, w.TargetKind = blocker, assistantwire.TodoWaitTargetBlocker
	}
	if w.HandoffTodoID != "" {
		w.TodoID, w.TargetKind = w.HandoffTodoID, assistantwire.TodoWaitTargetTodo
		return w
	}
	if repo, number, _, ok := mergetrain.ParsePRURL(w.URL); ok {
		w.TargetKind, w.RepoKey, w.PRNumber = assistantwire.TodoWaitTargetPullRequest, repo, number
		w.RepoID = assistantwire.TodoRepositoryID(repo)
		for _, binding := range repos {
			if u, err := url.Parse(binding.SourceSnapshot.Identity.CanonicalURL); err == nil &&
				strings.EqualFold(strings.TrimRight(u.Host+u.Path, "/"), repo) {
				w.RepoID = assistantwire.TodoRepositoryID(binding.RepoID)
				break
			}
		}
	}
	return w
}

type todoBoardRepository struct {
	RepoID assistantwire.TodoRepositoryID `json:"repo_id"`
	Label  string                         `json:"label"`
}

type todoBoardProjectGroup struct {
	Key          string                 `json:"key"`
	DirectionID  wireids.ConversationID `json:"direction_id,omitempty"`
	Project      string                 `json:"project,omitempty"`
	Label        string                 `json:"label,omitempty"`
	Repositories []todoBoardRepository  `json:"repositories,omitempty"`
	TodoIDs      []wireids.TodoID       `json:"todo_ids"`
	Counts       todoBoardProjectCounts `json:"counts"`
}

type todoBoardProjectCounts struct {
	Total    int `json:"total"`
	Open     int `json:"open"`
	NeedsYou int `json:"needs_you"`
}

// Each to-do belongs to one group: its explicit project, its bound repository set, or its direction's remaining
// work. The repository set keeps all bindings even when several repositories share a name.
func boardProjectGroups(list []listedTodo, repos map[string][]repository.TaskRepository, titles map[string]string) []todoBoardProjectGroup {
	groups := make(map[string]*todoBoardProjectGroup)
	for _, row := range list {
		direction := row.EffectiveDirectionID
		key := "direction:" + url.QueryEscape(direction)
		group := todoBoardProjectGroup{DirectionID: wireids.ConversationID(direction), Project: row.Project}
		if row.Project != "" {
			key += "/project:" + url.QueryEscape(row.Project)
			group.Label = cmp.Or(titles[row.Project], row.Project)
		} else if bindings := repos[row.ID]; len(bindings) > 0 {
			repositories := make([]todoBoardRepository, 0, len(bindings))
			for _, b := range bindings {
				label := cmp.Or(b.SourceSnapshot.Identity.Path, b.DirectoryAlias, b.RepoID)
				repositories = append(repositories, todoBoardRepository{RepoID: assistantwire.TodoRepositoryID(b.RepoID), Label: label})
			}
			slices.SortFunc(repositories, func(a, b todoBoardRepository) int { return cmp.Compare(a.RepoID, b.RepoID) })
			group.Repositories = repositories
			key += "/repositories"
			for _, repo := range repositories {
				key += "/" + url.QueryEscape(string(repo.RepoID))
			}
		} else {
			group.Label = row.EffectiveDirectionName
		}
		current := groups[key]
		if current == nil {
			group.Key = key
			current = &group
			groups[key] = current
		}
		current.TodoIDs = append(current.TodoIDs, wireids.TodoID(row.ID))
		current.Counts.Total++
		section, _ := classifyBoardSection(row)
		if isBoardOpenSection(section) {
			current.Counts.Open++
		}
		if section == boardSectionNeedsYou && !row.Quiet {
			current.Counts.NeedsYou++
		}
	}
	out := make([]todoBoardProjectGroup, 0, len(groups))
	for _, g := range groups {
		out = append(out, *g)
	}
	slices.SortFunc(out, func(a, b todoBoardProjectGroup) int { return cmp.Compare(a.Key, b.Key) })
	return out
}

type todoPendingDecision struct {
	TodoID  wireids.TodoID          `json:"todo_id"`
	AskID   assistantwire.TodoAskID `json:"ask_id"`
	AskedAt time.Time               `json:"asked_at"`
	Ask     *todoAsk                `json:"ask"`
}

func (s *Service) pendingBoardDecisions(ctx context.Context, rows []listedTodo) []todoPendingDecision {
	out := make([]todoPendingDecision, 0)
	for i := range rows {
		row := &rows[i]
		if row.DecisionReview != nil && row.DecisionReview.DismissalID != "" || !batchDecisionCandidate(row.Todo, row.Ask) {
			continue
		}
		round, err := s.askRound(ctx, row.ID, row.Ask.AskedAt.Format(timeKeyLayout))
		if err != nil || round == nil {
			continue
		}
		out = append(out, todoPendingDecision{
			TodoID: wireids.TodoID(row.ID), AskID: assistantwire.TodoAskID(projection.DecisionAskID(round.AskedAt)),
			AskedAt: round.AskedAt, Ask: row.Ask,
		})
	}
	slices.SortFunc(out, func(a, b todoPendingDecision) int {
		return cmp.Or(a.AskedAt.Compare(b.AskedAt), cmp.Compare(a.TodoID, b.TodoID))
	})
	return out
}
