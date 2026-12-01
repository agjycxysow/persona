package weeklyreview

import (
	"context"
	"encoding/json"
	"net/http"
	"slices"
	"sync"
	"testing"
	"time"

	"github.com/nwverse/persona/server/internal/modapi"
)

// fakePort is the core as the module sees it, in memory.
type fakePort struct {
	mu          sync.Mutex
	loc         *time.Location
	lang        string
	setting     json.RawMessage
	rows        map[string]json.RawMessage
	todos       []modapi.WeeklyReviewTodo
	todosErr    error
	messages    []time.Time
	messagesErr error
	loadErr     error
}

func newFakePort(t *testing.T) *fakePort {
	t.Helper()
	loc, err := time.LoadLocation("Asia/Shanghai")
	if err != nil {
		t.Fatal(err)
	}
	return &fakePort{loc: loc, lang: "en", rows: map[string]json.RawMessage{}}
}

func (p *fakePort) Location(context.Context) *time.Location { return p.loc }
func (p *fakePort) Lang(context.Context) string             { return p.lang }

func (p *fakePort) Setting(context.Context) json.RawMessage {
	p.mu.Lock()
	defer p.mu.Unlock()
	return p.setting
}

func (p *fakePort) PutSetting(_ context.Context, raw json.RawMessage) error {
	p.mu.Lock()
	defer p.mu.Unlock()
	p.setting = raw
	return nil
}

func (p *fakePort) Load(_ context.Context, key string) (json.RawMessage, error) {
	p.mu.Lock()
	defer p.mu.Unlock()
	if p.loadErr != nil {
		return nil, p.loadErr
	}
	return p.rows[key], nil
}

func (p *fakePort) Save(_ context.Context, key string, raw json.RawMessage) error {
	p.mu.Lock()
	defer p.mu.Unlock()
	p.rows[key] = append(json.RawMessage(nil), raw...)
	return nil
}

func (p *fakePort) Todos(context.Context) ([]modapi.WeeklyReviewTodo, error) {
	return slices.Clone(p.todos), p.todosErr
}

func (p *fakePort) OwnerMessages(_ context.Context, from, to time.Time) ([]time.Time, error) {
	var out []time.Time
	for _, m := range p.messages {
		if !m.Before(from) && m.Before(to) {
			out = append(out, m)
		}
	}
	return out, p.messagesErr
}

// fakeHost takes what the module registers.
type fakeHost struct {
	info     modapi.Info
	port     modapi.WeeklyReviewPort
	settings []modapi.Setting
	routes   map[string]http.HandlerFunc
	jobs     []string
}

func (h *fakeHost) Logf(string, ...any)                         {}
func (h *fakeHost) AddSetting(s modapi.Setting) error           { h.settings = append(h.settings, s); return nil }
func (h *fakeHost) AddScheduleFacts(modapi.ScheduleFacts) error { return nil }
func (h *fakeHost) AddHubRoute(pattern string, handler http.HandlerFunc) error {
	if h.routes == nil {
		h.routes = map[string]http.HandlerFunc{}
	}
	h.routes[pattern] = handler
	return nil
}
func (h *fakeHost) AddMCPTool(modapi.MCPTool) error { return nil }
func (h *fakeHost) AddBackgroundJob(name string, _ func(context.Context) error) error {
	h.jobs = append(h.jobs, name)
	return nil
}
func (h *fakeHost) Tasks() modapi.TaskPort                { return nil }
func (h *fakeHost) Todos() modapi.TodoPort                { return nil }
func (h *fakeHost) Inbox() modapi.InboxPort               { return nil }
func (h *fakeHost) Later() modapi.LaterPort               { return nil }
func (h *fakeHost) Schedule() modapi.SchedulePort         { return nil }
func (h *fakeHost) Feed() modapi.FeedPort                 { return nil }
func (h *fakeHost) Delivery() modapi.DeliveryPort         { return nil }
func (h *fakeHost) DayRecap() modapi.DayRecapPort         { return nil }
func (h *fakeHost) Prompts() modapi.PromptPort            { return nil }
func (h *fakeHost) WeeklyReview() modapi.WeeklyReviewPort { return h.port }
