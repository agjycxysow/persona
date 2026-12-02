package weeklyreview

import (
	"context"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"slices"
	"strings"
	"testing"
	"time"

	"github.com/nwverse/persona/server/internal/assistantwire"
	"github.com/nwverse/persona/server/internal/modapi"
)

// meetingWeek is a service at Friday 2026-12-04 17:30 in Shanghai with week 49's review ready (and week 48's before it),
// no to-dos and no messages: the owner's usual hours are working hours.
func meetingWeek(t *testing.T) (*service, *fakePort, *time.Location) {
	t.Helper()
	loc, _ := time.LoadLocation("Asia/Shanghai")
	now := time.Date(2026, 12, 4, 17, 30, 0, 0, loc)
	s, port := serviceAt(t, now)
	ctx := context.Background()
	for _, r := range []assistantwire.WeeklyReview{
		{ID: "2026-W48", State: assistantwire.WeeklyReviewStateReady, From: "2026-11-21T00:00:00+08:00", To: "2026-11-27T17:00:00+08:00",
			Version: 1, Title: "Week 48 review", UpdatedAt: "2026-11-27T17:00:05+08:00"},
		{ID: "2026-W49", State: assistantwire.WeeklyReviewStateReady, From: "2026-11-28T00:00:00+08:00", To: "2026-12-04T17:00:00+08:00",
			Version: 1, Title: "Week 49 review", UpdatedAt: "2026-12-04T17:00:05+08:00"},
	} {
		if err := s.records().put(ctx, r); err != nil {
			t.Fatal(err)
		}
	}
	return s, port, loc
}

func read(t *testing.T, s *service, id assistantwire.WeeklyReviewID) assistantwire.WeeklyReview {
	t.Helper()
	ctx := context.Background()
	r, found, err := s.records().review(ctx, id)
	if err != nil || !found {
		t.Fatalf("%s: %v %v", id, found, err)
	}
	newest, _ := s.newestReady(ctx, id)
	return s.withMeeting(ctx, r, newest, nil)
}

func TestMeetingSlots(t *testing.T) {
	s, port, loc := meetingWeek(t)
	at := func(day, hour, minute int) time.Time { return time.Date(2026, 12, day, hour, minute, 0, 0, loc) }
	slots := func() []string { return read(t, s, "2026-W49").Meeting.Slots }

	// Nothing on the calendar: the likeliest working hour of each of the next days (today's are past).
	r := read(t, s, "2026-W49")
	if r.Meeting == nil || r.Meeting.State != assistantwire.WeeklyReviewMeetingStateOffered || r.Meeting.Minutes != 30 ||
		!slices.Equal(r.Meeting.Slots, []string{"2026-12-05T10:00:00+08:00", "2026-12-06T10:00:00+08:00", "2026-12-07T10:00:00+08:00"}) {
		t.Fatalf("offered %+v", r.Meeting)
	}
	// An older review offers none.
	if old := read(t, s, "2026-W48"); old.Meeting != nil {
		t.Fatalf("week 48 %+v", old.Meeting)
	}

	// A timed to-do within half an hour of a slot takes it; one exactly half an hour before does not; a done one and
	// one with only a day never do.
	port.todos = []modapi.WeeklyReviewTodo{
		{ID: "a", State: modapi.WeeklyReviewTodoOpen, Due: at(5, 10, 15)},
		{ID: "b", State: modapi.WeeklyReviewTodoOpen, Due: at(6, 9, 30)},
		{ID: "c", State: modapi.WeeklyReviewTodoDone, Due: at(7, 10, 0)},
		{ID: "d", State: modapi.WeeklyReviewTodoOpen},
	}
	if got := slots(); !slices.Equal(got, []string{"2026-12-05T14:00:00+08:00", "2026-12-06T10:00:00+08:00", "2026-12-07T10:00:00+08:00"}) {
		t.Fatalf("around to-dos %v", got)
	}
	port.todos = nil

	// Quiet hours across midnight, and quiet hours that start inside a meeting.
	port.quiet, port.quietOn = [2]int{22 * 60, 11 * 60}, true
	if got := slots(); !slices.Equal(got, []string{"2026-12-05T14:00:00+08:00", "2026-12-06T14:00:00+08:00", "2026-12-07T14:00:00+08:00"}) {
		t.Fatalf("quiet until 11 %v", got)
	}
	port.quiet = [2]int{14*60 + 20, 15 * 60}
	if got := slots(); !slices.Equal(got, []string{"2026-12-05T10:00:00+08:00", "2026-12-06T10:00:00+08:00", "2026-12-07T10:00:00+08:00"}) {
		t.Fatalf("quiet from 14:20 %v", got)
	}
	port.quiet = [2]int{9 * 60, 18 * 60}
	for _, slot := range slots() {
		start, _ := time.Parse(time.RFC3339, slot)
		if overlapsQuiet(start.In(loc), 9*60, 18*60) {
			t.Fatalf("%s in the quiet hours", slot)
		}
	}
	if got := slots(); len(got) != 0 {
		t.Fatalf("working hours all quiet: %v", got)
	}
	port.quietOn = false

	// The owner's own hours, from their messages to Persona: evenings.
	for d := range 12 {
		port.messages = append(port.messages, at(1, 20, 5).AddDate(0, 0, -d))
	}
	if got := slots(); !slices.Equal(got, []string{"2026-12-04T20:00:00+08:00", "2026-12-05T20:00:00+08:00", "2026-12-06T20:00:00+08:00"}) {
		t.Fatalf("usual evenings %v", got)
	}
	// With the assistant source off they are not read.
	port.setting = json.RawMessage(`{"enabled":false,"weekday":5,"time":"17:00","sources":{"assistant":false}}`)
	if got := slots(); got[0] != "2026-12-05T10:00:00+08:00" {
		t.Fatalf("assistant off %v", got)
	}
}

func TestMeetingPick(t *testing.T) {
	ctx := context.Background()
	s, port, loc := meetingWeek(t)
	pick := func(choice assistantwire.WeeklyReviewMeetingChoice, at string) (assistantwire.WeeklyReview, error) {
		return s.pick(ctx, "2026-W49", assistantwire.WeeklyReviewMeetingPick{Choice: choice, At: at})
	}

	// A slot books a to-do due then, linked from the review; the to-do is the owner's, titled for the week.
	r, err := pick(assistantwire.WeeklyReviewMeetingChoiceSlot, "2026-12-06T10:00:00+08:00")
	// Times to move it to are still offered, its own not among them.
	if err != nil || r.Meeting.State != assistantwire.WeeklyReviewMeetingStateBooked || r.Meeting.At != "2026-12-06T10:00:00+08:00" ||
		r.Meeting.TodoID == "" || len(r.Meeting.Slots) == 0 || slices.Contains(r.Meeting.Slots, r.Meeting.At) {
		t.Fatalf("booked %+v %v", r.Meeting, err)
	}
	todo, ok := port.todo(r.Meeting.TodoID)
	if !ok || !todo.Due.Equal(time.Date(2026, 12, 6, 10, 0, 0, 0, loc)) || todo.Title != "Weekly review meeting · week 49" {
		t.Fatalf("to-do %+v", todo)
	}
	booked := r.Meeting.TodoID

	// Moved on the calendar: the review reads the new time.
	port.todos[slices.IndexFunc(port.todos, func(t modapi.WeeklyReviewTodo) bool { return t.ID == booked })].Due = time.Date(2026, 12, 7, 15, 30, 0, 0, loc)
	if got := read(t, s, "2026-W49").Meeting; got.At != "2026-12-07T15:30:00+08:00" || got.TodoID != booked {
		t.Fatalf("moved %+v", got)
	}

	// Picking again moves the same to-do: one meeting per review. Its own time is free to it.
	r, err = pick(assistantwire.WeeklyReviewMeetingChoiceSlot, "2026-12-05T10:00:00+08:00")
	if err != nil || r.Meeting.TodoID != booked || port.bookings != 1 {
		t.Fatalf("again %+v %v (%d to-dos made)", r.Meeting, err, port.bookings)
	}

	// A time that is not offered (taken meanwhile, or never offered) is refused and nothing changes.
	if _, err := pick(assistantwire.WeeklyReviewMeetingChoiceSlot, "2026-12-05T03:00:00+08:00"); err != errSlotGone {
		t.Fatalf("not offered: %v", err)
	}
	if _, err := pick(assistantwire.WeeklyReviewMeetingChoiceSlot, "tomorrow"); err != errPickInvalid {
		t.Fatalf("not a time: %v", err)
	}

	// Deleting the to-do cancels the meeting: times are offered again.
	_ = port.CancelMeeting(ctx, booked)
	if got := read(t, s, "2026-W49").Meeting; got.State != assistantwire.WeeklyReviewMeetingStateOffered || len(got.Slots) != 3 {
		t.Fatalf("to-do deleted %+v", got)
	}

	// Book, then the document only: the to-do goes; skip likewise.
	r, _ = pick(assistantwire.WeeklyReviewMeetingChoiceSlot, "2026-12-05T10:00:00+08:00")
	second := r.Meeting.TodoID
	if r, err = pick(assistantwire.WeeklyReviewMeetingChoiceDocument, ""); err != nil || r.Meeting.State != assistantwire.WeeklyReviewMeetingStateDocument {
		t.Fatalf("document %+v %v", r.Meeting, err)
	}
	if _, ok := port.todo(second); ok {
		t.Fatal("the meeting's to-do stayed")
	}
	// After skip the times are still offered: the owner can book after all.
	if r, err = pick(assistantwire.WeeklyReviewMeetingChoiceSkip, ""); err != nil || r.Meeting.State != assistantwire.WeeklyReviewMeetingStateSkipped || len(r.Meeting.Slots) != 3 {
		t.Fatalf("skip %+v %v", r.Meeting, err)
	}

	// Prepared again, a review keeps its meeting.
	r, _ = pick(assistantwire.WeeklyReviewMeetingChoiceSlot, "2026-12-05T10:00:00+08:00")
	if again, err := s.begin(ctx, time.Date(2026, 12, 4, 17, 30, 0, 0, loc)); err != nil || again.Meeting == nil || again.Meeting.TodoID != r.Meeting.TodoID {
		t.Fatalf("prepared again %+v %v", again.Meeting, err)
	}

	// An older review without a meeting offers none, and one being prepared or unknown takes no pick.
	if _, err := s.pick(ctx, "2026-W48", assistantwire.WeeklyReviewMeetingPick{Choice: assistantwire.WeeklyReviewMeetingChoiceSkip}); err != errMeetingNotReady {
		t.Fatalf("older: %v", err)
	}
	if _, err := s.pick(ctx, "2026-W49", assistantwire.WeeklyReviewMeetingPick{Choice: assistantwire.WeeklyReviewMeetingChoiceSkip}); err != errMeetingNotReady {
		t.Fatalf("preparing: %v", err)
	}
	if _, err := s.pick(ctx, "2026-W40", assistantwire.WeeklyReviewMeetingPick{Choice: assistantwire.WeeklyReviewMeetingChoiceSkip}); err != errReviewNotFound {
		t.Fatalf("unknown: %v", err)
	}
}

func TestMeetingEqualQuietHoursAndOlderSlotPick(t *testing.T) {
	ctx := context.Background()
	s, port, loc := meetingWeek(t)
	want := []string{"2026-12-05T10:00:00+08:00", "2026-12-06T10:00:00+08:00", "2026-12-07T10:00:00+08:00"}

	port.quietOn = true
	for _, q := range [][2]int{{0, 0}, {10 * 60, 10 * 60}, {0, 24 * 60}} {
		port.quiet = q
		if got := read(t, s, "2026-W49").Meeting.Slots; !slices.Equal(got, want) {
			t.Errorf("quiet %v slots = %v, want %v", q, got, want)
		}
	}
	port.quietOn = false

	w48, _, err := s.records().review(ctx, "2026-W48")
	if err != nil {
		t.Fatal(err)
	}
	w48.Meeting = &assistantwire.WeeklyReviewMeeting{State: assistantwire.WeeklyReviewMeetingStateSkipped, Minutes: 30}
	if err := s.records().put(ctx, w48); err != nil {
		t.Fatal(err)
	}
	if _, err := s.pick(ctx, "2026-W48", assistantwire.WeeklyReviewMeetingPick{
		Choice: assistantwire.WeeklyReviewMeetingChoiceSlot,
		At:     "2026-12-05T10:00:00+08:00",
	}); err != errMeetingNotReady {
		t.Errorf("older skipped review slot pick: err = %v, want %v", err, errMeetingNotReady)
	}
	if port.bookings != 0 {
		t.Errorf("older skipped review made %d bookings, want 0", port.bookings)
	}

	todoID, err := port.BookMeeting(ctx, "", "Weekly review meeting · week 48", "", time.Date(2026, 11, 28, 10, 0, 0, 0, loc))
	if err != nil {
		t.Fatal(err)
	}
	beforeBookings := port.bookings
	w48.Meeting = &assistantwire.WeeklyReviewMeeting{
		State:   assistantwire.WeeklyReviewMeetingStateBooked,
		At:      "2026-11-28T10:00:00+08:00",
		TodoID:  todoID,
		Minutes: 30,
	}
	if err := s.records().put(ctx, w48); err != nil {
		t.Fatal(err)
	}
	if _, err := s.pick(ctx, "2026-W48", assistantwire.WeeklyReviewMeetingPick{
		Choice: assistantwire.WeeklyReviewMeetingChoiceSlot,
		At:     "2026-12-06T10:00:00+08:00",
	}); err != errMeetingNotReady {
		t.Errorf("older booked review slot move: err = %v, want %v", err, errMeetingNotReady)
	}
	if port.bookings != beforeBookings {
		t.Errorf("older booked review made extra booking: %d -> %d", beforeBookings, port.bookings)
	}
	if _, err := s.pick(ctx, "2026-W48", assistantwire.WeeklyReviewMeetingPick{
		Choice: assistantwire.WeeklyReviewMeetingChoiceSkip,
	}); err != nil {
		t.Errorf("older booked review cancel via skip: %v", err)
	}
}

func TestMeetingRoute(t *testing.T) {
	s, _, _ := meetingWeek(t)
	do := func(id, body, role string) *httptest.ResponseRecorder {
		req := httptest.NewRequest(http.MethodPost, "/api/v1/weekly-reviews/"+id+"/meeting", strings.NewReader(body))
		req.SetPathValue("id", id)
		if role != "" {
			req.Header.Set(assistantwire.RoleHeader, role)
		}
		rec := httptest.NewRecorder()
		s.meetingRoute(rec, req)
		return rec
	}
	if rec := do("2026-W49", `{"choice":"slot","at":"2026-12-05T10:00:00+08:00"}`, "watch"); rec.Code != http.StatusForbidden {
		t.Fatalf("watch %d", rec.Code)
	}
	for body, code := range map[string]int{
		`{"choice":"slot","at":"2026-12-05T10:00:00+08:00","x":1}`: http.StatusBadRequest,
		`{"choice":"later"}`: http.StatusBadRequest,
		`{"choice":"slot","at":"2026-12-05T03:00:00+08:00"}`: http.StatusConflict,
	} {
		if rec := do("2026-W49", body, "full"); rec.Code != code {
			t.Errorf("%s: %d %s", body, rec.Code, rec.Body)
		}
	}
	if rec := do("2026-W40", `{"choice":"skip"}`, "full"); rec.Code != http.StatusNotFound {
		t.Fatalf("unknown %d", rec.Code)
	}
	rec := do("2026-W49", `{"choice":"slot","at":"2026-12-05T10:00:00+08:00"}`, "full")
	var got assistantwire.WeeklyReview
	if rec.Code != http.StatusOK || json.Unmarshal(rec.Body.Bytes(), &got) != nil || got.Meeting == nil ||
		got.Meeting.State != assistantwire.WeeklyReviewMeetingStateBooked {
		t.Fatalf("booked %d %s", rec.Code, rec.Body)
	}
}

// TestReadyPush: the week's scheduled review, once ready, pushes the owner once with the page it opens; preparing it
// again does not push again, and a review the owner prepared by hand is not pushed (#19126).
func TestReadyPush(t *testing.T) {
	ctx := context.Background()
	loc, _ := time.LoadLocation("Asia/Shanghai")
	now := time.Date(2026, 12, 4, 17, 0, 30, 0, loc)
	s, port := serviceAt(t, now)
	_, _, f := weekFacts(loc)
	port.todos, port.messages = f.todos, f.messages
	port.setting = json.RawMessage(`{"enabled":true,"weekday":5,"time":"17:00","sources":{"todos":true,"assistant":true,"conversations":false,"agents":false,"chats":false,"knowledge":false}}`)

	s.schedule(ctx)
	s.prepareWaiting(ctx)
	if want := []string{"Week 49 review is ready|Pick a time to go through it with Persona, or read it yourself.|/reviews/2026-W49"}; !slices.Equal(port.pushes, want) {
		t.Fatalf("pushes %q", port.pushes)
	}
	if _, err := s.begin(ctx, now); err != nil {
		t.Fatal(err)
	}
	s.prepareWaiting(ctx)
	if len(port.pushes) != 1 {
		t.Fatalf("pushed again: %q", port.pushes)
	}

	byHand, port2 := serviceAt(t, now)
	port2.todos = f.todos
	if _, err := byHand.begin(ctx, now); err != nil {
		t.Fatal(err)
	}
	byHand.prepareWaiting(ctx)
	if len(port2.pushes) != 0 {
		t.Fatalf("a review prepared by hand pushed %q", port2.pushes)
	}
}

func TestMeetingOlderStateAndRouteValidation(t *testing.T) {
	ctx := context.Background()
	s, port, loc := meetingWeek(t)

	// Older reviews with non-booked meeting states hide Meeting on read and refuse document/skip picks.
	for _, state := range []assistantwire.WeeklyReviewMeetingState{
		assistantwire.WeeklyReviewMeetingStateSkipped,
		assistantwire.WeeklyReviewMeetingStateDocument,
	} {
		w48, _, err := s.records().review(ctx, "2026-W48")
		if err != nil {
			t.Fatal(err)
		}
		w48.Meeting = &assistantwire.WeeklyReviewMeeting{State: state, Minutes: 30}
		if err := s.records().put(ctx, w48); err != nil {
			t.Fatal(err)
		}
		if got := read(t, s, "2026-W48"); got.Meeting != nil {
			t.Errorf("older review with %s state exposed Meeting = %+v, want nil", state, got.Meeting)
		}
		for _, choice := range []assistantwire.WeeklyReviewMeetingChoice{
			assistantwire.WeeklyReviewMeetingChoiceSkip,
			assistantwire.WeeklyReviewMeetingChoiceDocument,
		} {
			if _, err := s.pick(ctx, "2026-W48", assistantwire.WeeklyReviewMeetingPick{Choice: choice}); err != errMeetingNotReady {
				t.Errorf("older %s review pick(%s): err = %v, want %v", state, choice, err, errMeetingNotReady)
			}
		}
	}

	// Cancelling a live older booked meeting clears Meeting to nil, and an older review whose booked to-do
	// was already removed on the calendar refuses further picks with errMeetingNotReady.
	todoID, err := port.BookMeeting(ctx, "", "Weekly review meeting · week 48", "", time.Date(2026, 11, 28, 10, 0, 0, 0, loc))
	if err != nil {
		t.Fatal(err)
	}
	w48, _, _ := s.records().review(ctx, "2026-W48")
	w48.Meeting = &assistantwire.WeeklyReviewMeeting{
		State:   assistantwire.WeeklyReviewMeetingStateBooked,
		At:      "2026-11-28T10:00:00+08:00",
		TodoID:  todoID,
		Minutes: 30,
	}
	if err := s.records().put(ctx, w48); err != nil {
		t.Fatal(err)
	}
	cancelled, err := s.pick(ctx, "2026-W48", assistantwire.WeeklyReviewMeetingPick{Choice: assistantwire.WeeklyReviewMeetingChoiceSkip})
	if err != nil || cancelled.Meeting != nil {
		t.Errorf("older booked cancel: meeting = %+v, err = %v; want nil meeting and nil err", cancelled.Meeting, err)
	}
	if got := read(t, s, "2026-W48"); got.Meeting != nil {
		t.Errorf("older cancelled review read: meeting = %+v, want nil", got.Meeting)
	}
	if _, err := s.pick(ctx, "2026-W48", assistantwire.WeeklyReviewMeetingPick{Choice: assistantwire.WeeklyReviewMeetingChoiceDocument}); err != errMeetingNotReady {
		t.Errorf("older already-cancelled review second pick: err = %v, want %v", err, errMeetingNotReady)
	}

	goneTodo, err := port.BookMeeting(ctx, "", "Weekly review meeting · week 48", "", time.Date(2026, 11, 29, 10, 0, 0, 0, loc))
	if err != nil {
		t.Fatal(err)
	}
	_ = port.CancelMeeting(ctx, goneTodo)
	w48.Meeting = &assistantwire.WeeklyReviewMeeting{
		State:   assistantwire.WeeklyReviewMeetingStateBooked,
		At:      "2026-11-29T10:00:00+08:00",
		TodoID:  goneTodo,
		Minutes: 30,
	}
	if err := s.records().put(ctx, w48); err != nil {
		t.Fatal(err)
	}
	if _, err := s.pick(ctx, "2026-W48", assistantwire.WeeklyReviewMeetingPick{Choice: assistantwire.WeeklyReviewMeetingChoiceSkip}); err != errMeetingNotReady {
		t.Errorf("older review with deleted booked to-do: err = %v, want %v", err, errMeetingNotReady)
	}

	// document and skip reject non-empty at.
	for _, bad := range []assistantwire.WeeklyReviewMeetingPick{
		{Choice: assistantwire.WeeklyReviewMeetingChoiceSkip, At: "2026-12-05T10:00:00+08:00"},
		{Choice: assistantwire.WeeklyReviewMeetingChoiceDocument, At: "not-a-time"},
	} {
		if _, err := s.pick(ctx, "2026-W49", bad); err != errPickInvalid {
			t.Errorf("pick(%+v): err = %v, want %v", bad, err, errPickInvalid)
		}
	}

	// meetingRoute returns 413 on oversized bodies and 400 on trailing JSON tokens.
	do := func(body string) *httptest.ResponseRecorder {
		req := httptest.NewRequest(http.MethodPost, "/api/v1/weekly-reviews/2026-W49/meeting", strings.NewReader(body))
		req.SetPathValue("id", "2026-W49")
		req.Header.Set(assistantwire.RoleHeader, "full")
		rec := httptest.NewRecorder()
		s.meetingRoute(rec, req)
		return rec
	}
	oversized := `{"choice":"skip"` + strings.Repeat(" ", pickBodyMax+16) + `}`
	if rec := do(oversized); rec.Code != http.StatusRequestEntityTooLarge {
		t.Errorf("oversized body: status = %d, want %d (%s)", rec.Code, http.StatusRequestEntityTooLarge, rec.Body.String())
	}
	for _, trailing := range []string{
		`{"choice":"skip"}{"choice":"document"}`,
		`{"choice":"skip"} trailing`,
	} {
		if rec := do(trailing); rec.Code != http.StatusBadRequest {
			t.Errorf("trailing tokens %q: status = %d, want 400", trailing, rec.Code)
		}
	}
}
