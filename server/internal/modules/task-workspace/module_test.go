package taskworkspace

import (
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"slices"
	"strings"
	"testing"

	"github.com/nwverse/persona/server/internal/modapi"
)

type testTaskPort struct {
	modapi.TaskPort
	ready bool
}

func (p *testTaskPort) FleetReady() bool { return p.ready }

type testTodoPort struct {
	modapi.TodoPort
	loaded bool
}

func (p *testTodoPort) InventoryLoaded() bool { return p.loaded }

type testHost struct {
	modapi.Host
	mux   *http.ServeMux
	tasks testTaskPort
	todos testTodoPort
}

func (h *testHost) AddHubRoute(pattern string, handler http.HandlerFunc) error {
	h.mux.HandleFunc(pattern, handler)
	return nil
}

func (h *testHost) Tasks() modapi.TaskPort { return &h.tasks }
func (h *testHost) Todos() modapi.TodoPort { return &h.todos }

func TestTaskWorkspaceProbes(t *testing.T) {
	m := Module{}
	h := &testHost{mux: http.NewServeMux()}
	if err := m.Register(h); err != nil {
		t.Fatal(err)
	}
	get := func(path, role string) *httptest.ResponseRecorder {
		r := httptest.NewRequest(http.MethodGet, path, nil)
		r.Header.Set("X-Persona-Role", role)
		w := httptest.NewRecorder()
		h.mux.ServeHTTP(w, r)
		return w
	}
	for _, pattern := range m.Info().HubRoutes {
		path := strings.TrimPrefix(pattern, "GET ")
		for _, role := range []string{"answer", "extension"} {
			if w := get(path, role); w.Code != http.StatusForbidden {
				t.Errorf("%s for %s credentials = %d, want 403", pattern, role, w.Code)
			}
		}
	}
	w := get(modapi.TaskWorkspacePath+"/capabilities", "full")
	var features []string
	if err := json.Unmarshal(w.Body.Bytes(), &features); w.Code != http.StatusOK || err != nil || !slices.Equal(features, []string{"module.task-workspace"}) {
		t.Fatalf("capabilities = %d %s, err = %v", w.Code, w.Body, err)
	}
	for _, tc := range []struct {
		fleetReady, inventoryLoaded bool
		status                      int
	}{
		{false, true, http.StatusServiceUnavailable},
		{true, false, http.StatusServiceUnavailable},
		{true, true, http.StatusNoContent},
	} {
		h.tasks.ready, h.todos.loaded = tc.fleetReady, tc.inventoryLoaded
		if w := get(modapi.TaskWorkspacePath+"/health", "full"); w.Code != tc.status {
			t.Errorf("health with fleet ready = %v, inventory loaded = %v: got %d, want %d", tc.fleetReady, tc.inventoryLoaded, w.Code, tc.status)
		}
	}
}
