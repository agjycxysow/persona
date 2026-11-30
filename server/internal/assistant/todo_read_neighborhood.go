package assistant

import "github.com/nwverse/persona/server/internal/assistant/todo/projection"

// Membership indexes follow the same lock and write order as the to-do book.
type todoMembership map[string]map[string]struct{}

func (m *todoMembership) add(key, id string) {
	if *m == nil {
		*m = make(todoMembership)
	}
	group := (*m)[key]
	if group == nil {
		group = make(map[string]struct{})
		(*m)[key] = group
	}
	group[id] = struct{}{}
}

func (m todoMembership) remove(key, id string) {
	delete(m[key], id)
	if len(m[key]) == 0 {
		delete(m, key)
	}
}

// indexTodoLocked records or removes the indexed facts of a to-do. The book lock is held.
func (b *todoBook) indexTodoLocked(t *Todo, add bool) {
	index := func(m *todoMembership, key string) {
		if add {
			m.add(key, t.ID)
		} else {
			m.remove(key, t.ID)
		}
	}
	if t.PartOf != "" && t.PartOf != t.ID {
		index(&b.childrenByTodo, t.PartOf)
	}
	if t.DoneAt != nil {
		for _, key := range todoRelatedKeys(t) {
			index(&b.closedByRelation, key)
		}
	}
}

func todoRelatedKeys(t *Todo) []string {
	return projection.RelatedKeys(projection.Facts{Title: t.Title, PlanID: t.PlanID, PRURL: t.PRURL})
}

// todoSupersededFor follows only the legacy related-work keys of the failed starts in rows.
func (s *Service) todoSupersededFor(rows []listedTodo) map[string]bool {
	s.todos.mu.RLock()
	defer s.todos.mu.RUnlock()
	out := make(map[string]bool)
	for i := range rows {
		row := &rows[i]
		if row.StartError != "" && row.DoneAt != nil && s.todos.supersededLocked(&row.Todo) {
			out[row.ID] = true
		}
	}
	return out
}

func (b *todoBook) supersededLocked(t *Todo) bool {
	keys := todoRelatedKeys(t)
	seen := make(map[string]bool)
	visited := map[string]bool{t.ID: true}
	for len(keys) > 0 {
		key := keys[len(keys)-1]
		keys = keys[:len(keys)-1]
		if seen[key] {
			continue
		}
		seen[key] = true
		for id := range b.closedByRelation[key] {
			if visited[id] {
				continue
			}
			visited[id] = true
			related := b.todos[id]
			if related.StartError == "" {
				return true
			}
			keys = append(keys, todoRelatedKeys(related)...)
		}
	}
	return false
}
