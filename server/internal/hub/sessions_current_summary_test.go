package hub

import (
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"testing"

	"github.com/nwverse/persona/server/internal/proto"
)

func TestSessionCurrentSummaryAcrossListShapes(t *testing.T) {
	h := newTestHub(t)
	m := newMachine(h, MachineConfig{ID: "demo"})
	h.machines, h.byID["demo"] = []*Machine{m}, m
	m.sessions = []proto.Session{{
		MachineID: "demo",
		SessionID: "working",
		Status:    proto.StatusWorking,
		State:     proto.StateWorking,
		Activity:  "  running\n tests  ",
		LastText:  "fallback",
	}}

	for _, query := range []string{
		"",
		"summary=1&limit=50&machine_id=demo",
		"summary=0&limit=50&machine_id=demo",
		"summary=0&limit=50&machine_id=demo&session_id=working",
	} {
		t.Run(query, func(t *testing.T) {
			w := httptest.NewRecorder()
			h.listSessions(w, httptest.NewRequest(http.MethodGet, "/api/v1/sessions?"+query, nil))
			if w.Code != http.StatusOK {
				t.Fatalf("%s: %d %s", query, w.Code, w.Body.String())
			}
			var page struct {
				Sessions []map[string]json.RawMessage `json:"sessions"`
			}
			if err := json.Unmarshal(w.Body.Bytes(), &page); err != nil {
				t.Fatal(err)
			}
			if len(page.Sessions) != 1 {
				t.Fatalf("%s: sessions = %d in %s", query, len(page.Sessions), w.Body.String())
			}
			var got string
			if err := json.Unmarshal(page.Sessions[0]["current_summary"], &got); err != nil {
				t.Fatalf("%s: current_summary: %v in %s", query, err, w.Body.String())
			}
			if got != "running tests" {
				t.Fatalf("%s: current_summary = %q", query, got)
			}
		})
	}
}
