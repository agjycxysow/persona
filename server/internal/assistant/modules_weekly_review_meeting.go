package assistant

import (
	"context"
	"errors"
	"time"

	"github.com/nwverse/persona/server/internal/assistantwire"
	"github.com/nwverse/persona/server/internal/db"
	"github.com/nwverse/persona/server/internal/wireids"
)

// The weekly review's meeting (#19126, docs/assistant/weekly-review.md "Meeting"): the module books it as one of the
// owner's own to-dos, due at the time picked, and reads the time back from it, so moving or deleting the to-do on the
// calendar moves or cancels the meeting. Only Persona's own to-dos change: no calendar of the phone or of Lark.

// QuietHours are Settings › To-dos' quiet hours (todosV2QuietHours), as todo_v2_attention_gate.go reads them.
func (p weeklyReviewPort) QuietHours(ctx context.Context) (start, end int, ok bool) {
	w, ok := parseTodosV2QuietHours(p.s.settings(ctx).todosV2QuietHours())
	return w.startMin, w.endMin, ok
}

// BookMeeting moves the open to-do id to at, or makes a new personal to-do due at; either way the apps are told
// (editTodo, insertTodo).
func (p weeklyReviewPort) BookMeeting(ctx context.Context, id wireids.TodoID, title, notes string, at time.Time) (wireids.TodoID, error) {
	if err := p.s.ensureTodosLoaded(ctx); err != nil {
		return "", err
	}
	due := at.UTC()
	if id != "" {
		if cur, ok := p.s.todoNow(string(id)); ok && cur.DoneAt == nil {
			if _, err := p.s.editTodo(ctx, string(id), db.TodoEdit{SetDue: true, DueAt: &due}); err != nil {
				return "", err
			}
			return id, nil
		}
	}
	now := time.Now().UTC()
	t, err := p.s.insertTodo(ctx, db.TodoRow{ID: "todo_" + randomHex(8), Title: title, Notes: notes, CreatedAt: now,
		UpdatedAt: now, DueAt: &due, ItemType: db.ItemTypePersonal, After: []string{}})
	if err != nil {
		return "", err
	}
	return wireids.TodoID(t.ID), nil
}

// CancelMeeting deletes the meeting's to-do.
func (p weeklyReviewPort) CancelMeeting(ctx context.Context, id wireids.TodoID) error {
	if id == "" {
		return nil
	}
	if err := p.s.ensureTodosLoaded(ctx); err != nil {
		return err
	}
	if err := p.s.deleteTodo(ctx, string(id)); err != nil && !errors.Is(err, db.ErrTodoNotFound) {
		return err
	}
	return nil
}

// Push is the assistant's own push (pushResult) with the page it opens; the owner's settings decide where it rings.
func (p weeklyReviewPort) Push(ctx context.Context, title, body, link string) error {
	if !assistantwire.PushLinkOK(link) {
		return errors.New("weekly review push: not an app path: " + link)
	}
	_, err := p.s.pushResult(withCard(ctx, cardWeeklyReview), Notification{Subtitle: "Persona", Title: title, Body: body, Level: assistantwire.LevelP2,
		RelatedKey: "weekly-review:" + link, Link: link})
	return err
}
