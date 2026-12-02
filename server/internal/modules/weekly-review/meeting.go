package weeklyreview

import (
	"cmp"
	"context"
	"errors"
	"slices"
	"time"

	"github.com/nwverse/persona/server/internal/assistantwire"
	"github.com/nwverse/persona/server/internal/i18n"
	"github.com/nwverse/persona/server/internal/modapi"
	"github.com/nwverse/persona/server/internal/wireids"
)

// The review meeting (docs/assistant/weekly-review.md "Meeting", #19126): the newest ready review offers two or three
// free times in the next days; the owner's pick becomes one of their own to-dos, due then, and the review reads the
// time back from that to-do, so moving it on the calendar moves the meeting and deleting it offers times again. The
// slots are worked out each time the review is read, never kept, so none ever overlaps a timed to-do made since.

const (
	// meetingMinutes is how long the meeting is: a timed to-do within this of a slot's start overlaps it.
	meetingMinutes = 30
	// slotDays are the local days slots are looked for in (today and the next three); slotsMax how many are offered.
	slotDays = 4
	slotsMax = 3
	// slotLead is how soon the first slot may start.
	slotLead = time.Hour
	// activeLookback is how far back the owner's usual hours are read from; activeMin the fewest messages they need,
	// and activeShare the share of the busiest hour's messages an hour needs to count as usual.
	activeLookback = 28 * 24 * time.Hour
	activeMin      = 10
	activeShare    = 0.2
)

// usualHours are the hours of the day slots fall in when the owner's own are not known: working hours, likeliest first.
var usualHours = []int{10, 14, 16, 11, 15, 9, 17}

var (
	errReviewNotFound  = errors.New("no such review")
	errMeetingNotReady = errors.New("the review is not ready")
	errSlotGone        = errors.New("that time is no longer free")
	errPickInvalid     = errors.New(`choice must be "slot" (with at), "document" or "skip"`)
)

func meetingDuration() time.Duration { return meetingMinutes * time.Minute }

// withMeeting is r as a client reads it: its meeting brought up to date (the booked time from its to-do) and, on the
// newest review, the times free now, whatever the owner answered before (a booked meeting's own time is free to it,
// so it can be moved; after "document" or "skip" the owner can still pick one). An older review shows only a meeting
// it booked. todos are the owner's to-dos now (nil: read).
func (s *service) withMeeting(ctx context.Context, r assistantwire.WeeklyReview, newest bool, todos []modapi.WeeklyReviewTodo) assistantwire.WeeklyReview {
	if r.State != assistantwire.WeeklyReviewStateReady || (r.Meeting == nil && !newest) {
		return r
	}
	if !newest && r.Meeting.State != assistantwire.WeeklyReviewMeetingStateBooked {
		r.Meeting = nil
		return r
	}
	m := assistantwire.WeeklyReviewMeeting{State: assistantwire.WeeklyReviewMeetingStateOffered, Minutes: meetingMinutes}
	if r.Meeting != nil {
		m = *r.Meeting
		m.Slots = nil
	}
	if todos == nil && (newest || m.State == assistantwire.WeeklyReviewMeetingStateBooked) {
		var err error
		if todos, err = s.port.Todos(ctx); err != nil {
			s.logf("meeting: read the to-dos: %v", err)
			r.Meeting = &m
			return r
		}
	}
	loc := s.port.Location(ctx)
	if m.State == assistantwire.WeeklyReviewMeetingStateBooked {
		if t, ok := todoOf(todos, m.TodoID); ok && t.State != modapi.WeeklyReviewTodoCancelled && !t.Due.IsZero() {
			m.At = stamp(t.Due, loc)
		} else {
			// The to-do is gone (deleted, cancelled, or no longer timed): the meeting is cancelled, and times are
			// offered again while this is the newest review.
			if !newest {
				r.Meeting = nil
				return r
			}
			m = assistantwire.WeeklyReviewMeeting{State: assistantwire.WeeklyReviewMeetingStateOffered, Minutes: meetingMinutes}
		}
	}
	if newest {
		mine := wireids.TodoID("")
		if m.State == assistantwire.WeeklyReviewMeetingStateBooked {
			mine = m.TodoID
		}
		for _, at := range s.slots(ctx, loc, todos, mine) {
			if slot := stamp(at, loc); slot != m.At { // the booked time is not offered as another
				m.Slots = append(m.Slots, slot)
			}
		}
	}
	r.Meeting = &m
	return r
}

func todoOf(todos []modapi.WeeklyReviewTodo, id wireids.TodoID) (modapi.WeeklyReviewTodo, bool) {
	if id == "" {
		return modapi.WeeklyReviewTodo{}, false
	}
	i := slices.IndexFunc(todos, func(t modapi.WeeklyReviewTodo) bool { return t.ID == id })
	if i < 0 {
		return modapi.WeeklyReviewTodo{}, false
	}
	return todos[i], true
}

// slots are the free meeting times from now: on the hour, within the owner's usual hours, the best of each of the next
// slotDays local days first, then the next best; none overlaps a timed open to-do (except the meeting's own, mine) or
// the quiet hours. Soonest first.
func (s *service) slots(ctx context.Context, loc *time.Location, todos []modapi.WeeklyReviewTodo, mine wireids.TodoID) []time.Time {
	now := s.now().In(loc)
	var busy []time.Time
	for _, t := range todos {
		if t.State == modapi.WeeklyReviewTodoOpen && !t.Due.IsZero() && t.ID != mine {
			busy = append(busy, t.Due)
		}
	}
	quietStart, quietEnd, quiet := s.port.QuietHours(ctx)
	hours := s.usualHours(ctx, loc)
	free := func(at time.Time) bool {
		if at.Before(now.Add(slotLead)) {
			return false
		}
		if quiet && overlapsQuiet(at, quietStart, quietEnd) {
			return false
		}
		return !slices.ContainsFunc(busy, func(due time.Time) bool {
			return due.After(at.Add(-meetingDuration())) && due.Before(at.Add(meetingDuration()))
		})
	}
	var picked, rest []time.Time
	today := time.Date(now.Year(), now.Month(), now.Day(), 0, 0, 0, 0, loc)
	for d := range slotDays {
		day := today.AddDate(0, 0, d)
		first := true
		for _, h := range hours {
			at := time.Date(day.Year(), day.Month(), day.Day(), h, 0, 0, 0, loc)
			if !free(at) {
				continue
			}
			if first {
				picked, first = append(picked, at), false
			} else {
				rest = append(rest, at)
			}
		}
	}
	picked = append(picked, rest...)
	if len(picked) > slotsMax {
		picked = picked[:slotsMax]
	}
	slices.SortFunc(picked, time.Time.Compare)
	return picked
}

// overlapsQuiet says whether a meeting starting at at overlaps the quiet hours [start, end) (minutes after local
// midnight; start after end spans midnight).
func overlapsQuiet(at time.Time, start, end int) bool {
	start = ((start % 1440) + 1440) % 1440
	end = ((end % 1440) + 1440) % 1440
	if start == end {
		return false
	}
	in := func(m int) bool {
		m = ((m % 1440) + 1440) % 1440
		if start < end {
			return m >= start && m < end
		}
		return m >= start || m < end
	}
	begin := at.Hour()*60 + at.Minute()
	for m := begin; m < begin+meetingMinutes; m++ {
		if in(m) {
			return true
		}
	}
	return false
}

// usualHours are the hours of the day the owner usually writes to Persona, busiest first, from the last four weeks of
// message times; with the assistant source off or too few messages, working hours.
func (s *service) usualHours(ctx context.Context, loc *time.Location) []int {
	if !settingsOf(s.port.Setting(ctx)).Sources.Assistant {
		return usualHours
	}
	now := s.now()
	times, err := s.port.OwnerMessages(ctx, now.Add(-activeLookback), now)
	if err != nil || len(times) < activeMin {
		return usualHours
	}
	var count [24]int
	for _, t := range times {
		count[t.In(loc).Hour()]++
	}
	peak := slices.Max(count[:])
	var hours []int
	for h, n := range count {
		if float64(n) >= activeShare*float64(peak) {
			hours = append(hours, h)
		}
	}
	slices.SortStableFunc(hours, func(a, b int) int { return cmp.Compare(count[b], count[a]) })
	return hours
}

// pick applies the owner's pick to review id: a slot books (or moves) the meeting's to-do; document or skip cancels a
// booked one. It answers the review as a client reads it.
func (s *service) pick(ctx context.Context, id assistantwire.WeeklyReviewID, p assistantwire.WeeklyReviewMeetingPick) (assistantwire.WeeklyReview, error) {
	s.mu.Lock()
	defer s.mu.Unlock()
	r, found, err := s.records().review(ctx, id)
	if err != nil {
		return r, err
	}
	if !found {
		return r, errReviewNotFound
	}
	if r.State != assistantwire.WeeklyReviewStateReady {
		return r, errMeetingNotReady
	}
	newest, err := s.newestReady(ctx, id)
	if err != nil {
		return r, err
	}
	if !newest && (r.Meeting == nil || r.Meeting.State != assistantwire.WeeklyReviewMeetingStateBooked) {
		return r, errMeetingNotReady // an older review offers no meeting
	}
	todos, err := s.port.Todos(ctx)
	if err != nil {
		return r, err
	}
	var booked wireids.TodoID
	if r.Meeting != nil && r.Meeting.State == assistantwire.WeeklyReviewMeetingStateBooked {
		if t, ok := todoOf(todos, r.Meeting.TodoID); ok && t.State != modapi.WeeklyReviewTodoCancelled && !t.Due.IsZero() {
			booked = r.Meeting.TodoID
		}
	}
	if !newest && booked == "" {
		return r, errMeetingNotReady
	}
	loc := s.port.Location(ctx)
	l := s.lang(ctx)
	switch p.Choice {
	case assistantwire.WeeklyReviewMeetingChoiceSlot:
		if !newest {
			return r, errMeetingNotReady
		}
		at, err := time.Parse(time.RFC3339, p.At)
		if err != nil {
			return r, errPickInvalid
		}
		if !slices.ContainsFunc(s.slots(ctx, loc, todos, booked), at.Equal) {
			return r, errSlotGone
		}
		from, err1 := time.Parse(time.RFC3339, r.From)
		end, err2 := time.Parse(time.RFC3339, r.To)
		if err := errors.Join(err1, err2); err != nil {
			return r, err
		}
		_, _, _, week := windowAt(end, loc)
		title := i18n.T(l, "weekly-review.meeting_todo_title", i18n.Args{"week": week})
		notes := i18n.T(l, "weekly-review.meeting_todo_notes", i18n.Args{"from": from.In(loc).Format(time.DateOnly),
			"to": end.Add(-time.Nanosecond).In(loc).Format(time.DateOnly)})
		todo, err := s.port.BookMeeting(ctx, booked, title, notes, at)
		if err != nil {
			return r, err
		}
		r.Meeting = &assistantwire.WeeklyReviewMeeting{State: assistantwire.WeeklyReviewMeetingStateBooked, At: stamp(at, loc),
			TodoID: todo, Minutes: meetingMinutes}
	case assistantwire.WeeklyReviewMeetingChoiceDocument, assistantwire.WeeklyReviewMeetingChoiceSkip:
		if p.At != "" {
			return r, errPickInvalid
		}
		if booked != "" {
			if err := s.port.CancelMeeting(ctx, booked); err != nil {
				return r, err
			}
		}
		if !newest {
			r.Meeting = nil
			break
		}
		state := assistantwire.WeeklyReviewMeetingStateDocument
		if p.Choice == assistantwire.WeeklyReviewMeetingChoiceSkip {
			state = assistantwire.WeeklyReviewMeetingStateSkipped
		}
		r.Meeting = &assistantwire.WeeklyReviewMeeting{State: state, Minutes: meetingMinutes}
	default:
		return r, errPickInvalid
	}
	if err := s.records().put(ctx, r); err != nil {
		return r, err
	}
	todos, _ = s.port.Todos(ctx) // the booked to-do as it is now; nil on a failure reads them again
	return s.withMeeting(ctx, r, newest, todos), nil
}

// newestReady says whether id is the newest review in the index (the one a meeting is offered for once it is ready;
// while it is prepared again no older review offers one).
func (s *service) newestReady(ctx context.Context, id assistantwire.WeeklyReviewID) (bool, error) {
	idx, err := s.records().list(ctx)
	if err != nil || len(idx.Reviews) == 0 {
		return false, err
	}
	return idx.Reviews[0].ID == id, nil
}
