package weeklyreview

import (
	"cmp"
	"errors"
	"slices"
	"strings"
	"time"

	"github.com/nwverse/persona/server/internal/assistantwire"
	"github.com/nwverse/persona/server/internal/i18n"
	"github.com/nwverse/persona/server/internal/modapi"
)

// What a review read: each source's switch, and what it gave or why it gave nothing.
type facts struct {
	todosOn, assistantOn bool
	todos                []modapi.WeeklyReviewTodo
	todosErr             error
	messages             []time.Time
	messagesErr          error
	// content is the switches of the sources the day digests read; digests are the days digested, digestErr why the
	// last day that could not be was not.
	content   contentOn
	digests   []digest
	digestErr error
}

func (f facts) todosRead() bool    { return f.todosOn && f.todosErr == nil }
func (f facts) messagesRead() bool { return f.assistantOn && f.messagesErr == nil }
func (f facts) digestsRead() bool  { return f.content.any() && len(f.digests) > 0 }

// narrate: some day was digested and the model did not fail on any (it would fail on the narrative too).
func (f facts) narrate() bool { return f.digestsRead() && !errors.Is(f.digestErr, errSummarize) }

// nothingRead: some source was on and none of those could be read.
func (f facts) nothingRead() bool {
	return (f.todosOn || f.assistantOn || f.content.any()) && !f.todosRead() && !f.messagesRead() && !f.digestsRead()
}

// The bounds of the pages.
const (
	doneItems    = 10
	stuckItems   = 8
	effortBars   = 6
	stuckAfter   = 72 * time.Hour
	rhythmWindow = 3 // hours: the busiest stretch the rhythm page names
)

// pagesOf is the review's pages and the sources it read, for the window [from, to) in the owner's zone loc and
// language l. Every number is worked out here, once; the clients draw the pages as they are.
func pagesOf(l i18n.Lang, loc *time.Location, from, to time.Time, f facts) ([]assistantwire.WeeklyReviewPage, []assistantwire.WeeklyReviewSourceUse) {
	t := func(key string, args ...i18n.Args) string { return i18n.T(l, "weekly-review."+key, args...) }
	// Only the window's messages count, whatever the port handed over.
	f.messages = slices.DeleteFunc(slices.Clone(f.messages), func(m time.Time) bool { return m.Before(from) || !m.Before(to) })
	var done, created, stuck, worked []modapi.WeeklyReviewTodo
	if f.todosRead() {
		for _, td := range f.todos {
			in := func(at time.Time) bool { return !at.IsZero() && !at.Before(from) && at.Before(to) }
			if td.State == modapi.WeeklyReviewTodoDone && in(td.Closed) {
				done = append(done, td)
			}
			if in(td.Created) {
				created = append(created, td)
			}
			if td.State == modapi.WeeklyReviewTodoOpen && td.Created.Before(to) && to.Sub(td.Updated) >= stuckAfter {
				stuck = append(stuck, td)
			}
			if in(td.Created) || in(td.Closed) || (td.State == modapi.WeeklyReviewTodoOpen && in(td.Updated)) {
				worked = append(worked, td)
			}
		}
	}

	var pages []assistantwire.WeeklyReviewPage
	summary := assistantwire.WeeklyReviewPage{Kind: assistantwire.WeeklyReviewPageKindSummary, Title: t("page_summary")}
	switch {
	case f.todosRead():
		summary.Lead = t("lead_summary", i18n.Args{"done": len(done), "new": len(created)})
		summary.Measures = append(summary.Measures,
			assistantwire.WeeklyReviewMeasure{Label: t("measure_done"), Value: len(done), Unit: assistantwire.WeeklyReviewUnitTodos},
			assistantwire.WeeklyReviewMeasure{Label: t("measure_new"), Value: len(created), Unit: assistantwire.WeeklyReviewUnitTodos})
	case f.messagesRead():
		summary.Lead = t("lead_summary_messages", i18n.Args{"count": len(f.messages)})
	case f.digestsRead():
		summary.Lead = t("lead_summary_days", i18n.Args{"count": len(f.digests)})
	default:
		summary.Lead = t("lead_summary_empty")
	}
	if f.messagesRead() {
		summary.Measures = append(summary.Measures, assistantwire.WeeklyReviewMeasure{
			Label: t("measure_messages"), Value: len(f.messages), Unit: assistantwire.WeeklyReviewUnitMessages})
	}
	pages = append(pages, summary)

	if f.todosRead() {
		pages = append(pages, donePage(t, loc, done), stuckPage(t, to, stuck), effortPage(t, worked))
	}
	if f.messagesRead() {
		pages = append(pages, rhythmPage(t, loc, from, to, f.messages))
	}
	sourcesPage, uses := sourcesOf(t, loc, from, to, f)
	return append(pages, sourcesPage), uses
}

func donePage(t func(string, ...i18n.Args) string, loc *time.Location, done []modapi.WeeklyReviewTodo) assistantwire.WeeklyReviewPage {
	p := assistantwire.WeeklyReviewPage{Kind: assistantwire.WeeklyReviewPageKindDone, Title: t("page_done")}
	slices.SortFunc(done, func(a, b modapi.WeeklyReviewTodo) int {
		return cmp.Or(b.Closed.Compare(a.Closed), strings.Compare(string(a.ID), string(b.ID)))
	})
	if len(done) == 0 {
		p.Lead = t("lead_done_none")
		return p
	}
	for i, td := range done {
		if i == doneItems {
			p.More = len(done) - doneItems
			break
		}
		p.Items = append(p.Items, assistantwire.WeeklyReviewItem{Text: td.Title, Project: td.Project, At: stamp(td.Closed, loc)})
	}
	return p
}

func stuckPage(t func(string, ...i18n.Args) string, to time.Time, stuck []modapi.WeeklyReviewTodo) assistantwire.WeeklyReviewPage {
	p := assistantwire.WeeklyReviewPage{Kind: assistantwire.WeeklyReviewPageKindStuck, Title: t("page_stuck")}
	slices.SortFunc(stuck, func(a, b modapi.WeeklyReviewTodo) int {
		return cmp.Or(a.Updated.Compare(b.Updated), strings.Compare(string(a.ID), string(b.ID)))
	})
	if len(stuck) == 0 {
		p.Lead = t("lead_stuck_none")
		return p
	}
	p.Lead = t("lead_stuck", i18n.Args{"count": len(stuck)})
	for i, td := range stuck {
		if i == stuckItems {
			p.More = len(stuck) - stuckItems
			break
		}
		days := int(to.Sub(td.Updated) / (24 * time.Hour))
		p.Items = append(p.Items, assistantwire.WeeklyReviewItem{
			Text: td.Title, Project: td.Project, Detail: t("stuck_days", i18n.Args{"count": days})})
	}
	return p
}

// effortPage counts the to-dos worked on in the window (made, closed, or open and changed) by project, largest first;
// beyond effortBars the rest are one bar.
func effortPage(t func(string, ...i18n.Args) string, worked []modapi.WeeklyReviewTodo) assistantwire.WeeklyReviewPage {
	p := assistantwire.WeeklyReviewPage{Kind: assistantwire.WeeklyReviewPageKindEffort, Title: t("page_effort")}
	if len(worked) == 0 {
		p.Lead = t("lead_effort_none")
		return p
	}
	count := map[string]int{}
	for _, td := range worked {
		count[td.Project]++
	}
	projects := make([]string, 0, len(count))
	for name := range count {
		projects = append(projects, name)
	}
	slices.SortFunc(projects, func(a, b string) int {
		return cmp.Or(count[b]-count[a], noProjectLast(a, b), strings.Compare(a, b))
	})
	label := func(project string) string {
		if project == "" {
			return t("no_project")
		}
		return project
	}
	rest := 0
	for i, name := range projects {
		if i >= effortBars-1 && len(projects) > effortBars {
			rest += count[name]
			continue
		}
		p.Measures = append(p.Measures, assistantwire.WeeklyReviewMeasure{
			Label: label(name), Value: count[name], Unit: assistantwire.WeeklyReviewUnitTodos})
	}
	if rest > 0 {
		p.Measures = append(p.Measures, assistantwire.WeeklyReviewMeasure{
			Label: t("other_projects"), Value: rest, Unit: assistantwire.WeeklyReviewUnitTodos})
	}
	top := projects[0]
	p.Lead = t("lead_effort", i18n.Args{"project": label(top), "share": count[top] * 100 / len(worked)})
	return p
}

// rhythmPage lays the owner's messages out by local day and hour, every day the window touches, and names the
// busiest rhythmWindow hours of the day across the week.
func rhythmPage(t func(string, ...i18n.Args) string, loc *time.Location, from, to time.Time, messages []time.Time) assistantwire.WeeklyReviewPage {
	p := assistantwire.WeeklyReviewPage{Kind: assistantwire.WeeklyReviewPageKindRhythm, Title: t("page_rhythm")}
	first := from.In(loc)
	last := to.In(loc).Add(-time.Nanosecond)
	index := map[string]int{}
	for d := time.Date(first.Year(), first.Month(), first.Day(), 0, 0, 0, 0, loc); !d.After(last); d = d.AddDate(0, 0, 1) {
		date := d.Format(time.DateOnly)
		index[date] = len(p.Days)
		p.Days = append(p.Days, assistantwire.WeeklyReviewDay{Date: date, Hours: make([]int, 24)})
	}
	var byHour [24]int
	for _, m := range messages {
		local := m.In(loc)
		if i, ok := index[local.Format(time.DateOnly)]; ok {
			p.Days[i].Hours[local.Hour()]++
			byHour[local.Hour()]++
		}
	}
	if len(messages) == 0 {
		p.Lead = t("lead_rhythm_none")
		return p
	}
	best, start := -1, 0
	for h := 0; h+rhythmWindow <= 24; h++ {
		sum := 0
		for k := h; k < h+rhythmWindow; k++ {
			sum += byHour[k]
		}
		if sum > best {
			best, start = sum, h
		}
	}
	clock := func(h int) string { return time.Date(2000, 1, 1, h%24, 0, 0, 0, time.UTC).Format("15:04") }
	p.Lead = t("lead_rhythm", i18n.Args{"count": len(messages), "from": clock(start), "to": clock(start + rhythmWindow)})
	return p
}

// sourcesOf is the last page, what the review read over which window, and each source's use.
func sourcesOf(t func(string, ...i18n.Args) string, loc *time.Location, from, to time.Time, f facts) (assistantwire.WeeklyReviewPage, []assistantwire.WeeklyReviewSourceUse) {
	const at = "2006-01-02 15:04"
	p := assistantwire.WeeklyReviewPage{
		Kind: assistantwire.WeeklyReviewPageKindSources, Title: t("page_sources"),
		Lead: t("lead_sources", i18n.Args{"from": from.In(loc).Format(at), "to": to.In(loc).Format(at)}),
	}
	use := func(source assistantwire.WeeklyReviewSource, on bool, err error, n int, name, detail string) assistantwire.WeeklyReviewSourceUse {
		u := assistantwire.WeeklyReviewSourceUse{Source: source}
		switch {
		case !on:
			u.Note = t("source_off")
		case err != nil:
			u.Note = t("source_failed")
		default:
			u.Used, u.Count = true, n
		}
		item := assistantwire.WeeklyReviewItem{Text: name, Detail: detail}
		if !u.Used {
			item.Detail = u.Note
		}
		p.Items = append(p.Items, item)
		return u
	}
	// The digests' sources share their days: read when any day was digested, and counted over the days.
	var sum digest
	for _, d := range f.digests {
		sum.Words, sum.Agents, sum.ChatDays = sum.Words+d.Words, sum.Agents+d.Agents, sum.ChatDays+d.ChatDays
		sum.Lines, sum.Meetings = sum.Lines+d.Lines, sum.Meetings+d.Meetings
	}
	var digestErr error
	if len(f.digests) == 0 {
		digestErr = f.digestErr
	}
	content := func(source assistantwire.WeeklyReviewSource, on bool, n int, name, detail string) assistantwire.WeeklyReviewSourceUse {
		u := use(source, on, digestErr, n, name, detail)
		if on && errors.Is(f.digestErr, errSummarize) { // some day was read but not condensed
			u.Note = t("source_unsummarized")
			p.Items[len(p.Items)-1].Detail = u.Note
		}
		return u
	}
	uses := []assistantwire.WeeklyReviewSourceUse{
		use(assistantwire.WeeklyReviewSourceTodos, f.todosOn, f.todosErr, len(f.todos),
			t("source_todos"), t("source_todos_detail", i18n.Args{"count": len(f.todos)})),
		use(assistantwire.WeeklyReviewSourceAssistant, f.assistantOn, f.messagesErr, len(f.messages),
			t("source_assistant"), t("source_assistant_detail")),
		content(assistantwire.WeeklyReviewSourceConversations, f.content.conversations, sum.Words,
			t("source_conversations"), t("source_conversations_detail", i18n.Args{"count": sum.Words})),
		content(assistantwire.WeeklyReviewSourceAgents, f.content.agents, sum.Agents,
			t("source_agents"), t("source_agents_detail", i18n.Args{"count": sum.Agents})),
		content(assistantwire.WeeklyReviewSourceChats, f.content.chats, sum.ChatDays,
			t("source_chats"), t("source_chats_detail", i18n.Args{"count": sum.ChatDays})),
		content(assistantwire.WeeklyReviewSourceKnowledge, f.content.knowledge, sum.Lines+sum.Meetings,
			t("source_knowledge"), t("source_knowledge_detail", i18n.Args{"lines": sum.Lines, "meetings": sum.Meetings})),
	}
	return p, uses
}

// noProjectLast orders the to-dos without a project after those of a project with as many.
func noProjectLast(a, b string) int {
	switch {
	case a == "" && b != "":
		return 1
	case a != "" && b == "":
		return -1
	}
	return 0
}
