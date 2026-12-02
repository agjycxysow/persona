package hub

import (
	"encoding/json"
	"net/http"
	"strings"
	"testing"

	"github.com/nwverse/persona/server/internal/assistantwire"
	"github.com/nwverse/persona/server/internal/extwire"
)

func TestPersonalTodosRelayFollowsTheSelectedManager(t *testing.T) {
	h, srv := healthIntakeHub(t)
	answer := func(status int) func(string, json.RawMessage) (any, error) {
		return func(method string, params json.RawMessage) (any, error) {
			if method != assistantwire.MethodHTTP {
				return map[string]any{}, nil
			}
			var req assistantwire.HTTPRequest
			if err := json.Unmarshal(params, &req); err != nil {
				t.Error(err)
			}
			if role := http.Header(req.Header).Get(assistantwire.RoleHeader); role != roleFull {
				t.Errorf("relayed role = %q, want %q", role, roleFull)
			}
			return assistantwire.HTTPResponse{Status: status, Body: []byte(`{"reached_manager":true}`)}, nil
		}
	}
	connectGuardManager(t, h, srv.URL, assistantwire.AssistantID, answer(http.StatusNotFound))
	const enabled = "checklist-manager"
	connectGuardManager(t, h, srv.URL, enabled, answer(http.StatusOK))
	mux := h.routes()
	for _, pattern := range assistantwire.Routes {
		method, path, _ := strings.Cut(pattern, " ")
		if !strings.HasPrefix(path, assistantwire.PersonalTodosPath+"/") {
			continue
		}
		if scope := extwire.RouteScopes[pattern]; scope != "" {
			t.Errorf("%s opens to extension scope %q", pattern, scope)
		}
		path = strings.ReplaceAll(path, "{id}", "todo_example")
		if code, out := call(t, mux, method, path, "", ""); code != http.StatusUnauthorized {
			t.Errorf("unauthenticated %s: %d %v", pattern, code, out)
		}
		if code, out := call(t, mux, method, path, h.cfg.Token, ""); code != http.StatusNotFound || out["reached_manager"] != true {
			t.Errorf("module off on the default manager for %s: %d %v", pattern, code, out)
		}
		if code, out := call(t, mux, method, path+"?manager="+enabled, h.cfg.Token, ""); code != http.StatusOK || out["reached_manager"] != true {
			t.Errorf("module on for the selected manager for %s: %d %v", pattern, code, out)
		}
	}
}
