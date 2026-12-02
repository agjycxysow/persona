package assistant

import (
	"errors"
	"net/http"
	"slices"
	"testing"

	"github.com/nwverse/persona/server/internal/assistant/kernel"
	"github.com/nwverse/persona/server/internal/assistant/repositorystore"
	"github.com/nwverse/persona/server/internal/modapi"
)

const taskWorkspaceID = "task-workspace"
const taskWorkspacePrefix = "/api/v1/modules/task-workspace"

func taskWorkspaceEnv(t *testing.T, st Store) *todoEnv {
	t.Helper()
	f := newFakeHub().withMachine()
	s := withSettings(t, f, New(Options{
		Hub: f, Store: func() Store { return st }, Logf: testLogf(t),
		ModulesOff: ReadModuleSwitch(t.Context(), st, t.Logf),
	}))
	return &todoEnv{t: t, s: s, f: f}
}

func TestTaskWorkspaceModuleSwitch(t *testing.T) {
	st := &memStore{}
	compiled := slices.ContainsFunc(kernel.Builtin(), func(m modapi.Module) bool { return m.Info().ID == taskWorkspaceID })
	assert := func(e *todoEnv, enabled bool) {
		t.Helper()
		if got := slices.Contains(e.s.moduleFeatures(), "module."+taskWorkspaceID); got != enabled {
			t.Errorf("published module flag = %v, want %v", got, enabled)
		}
		for _, route := range []struct {
			path   string
			status int
		}{
			{taskWorkspacePrefix + "/health", http.StatusNoContent},
			{taskWorkspacePrefix + "/capabilities", http.StatusOK},
		} {
			if got := slices.Contains(e.s.Routes(), "GET "+route.path); got != enabled {
				t.Errorf("%s registered = %v, want %v", route.path, got, enabled)
			}
			want := http.StatusNotFound
			if enabled {
				want = route.status
			}
			if w := e.do(http.MethodGet, route.path, ""); w.Code != want {
				t.Errorf("GET %s = %d %s, want %d", route.path, w.Code, w.Body, want)
			}
		}
		if w := e.do(http.MethodGet, taskWorkspacePrefix+"/unknown", ""); w.Code != http.StatusNotFound {
			t.Errorf("unknown module route = %d %s, want 404", w.Code, w.Body)
		}
	}
	put := func(key string, value any) {
		t.Helper()
		if err := st.PutSetting(t.Context(), key, value); err != nil {
			t.Fatal(err)
		}
	}
	assert(taskWorkspaceEnv(t, st), false)
	put(settingsKey, map[string]bool{"tasks_kernel": true})
	assert(taskWorkspaceEnv(t, st), false)
	put(modulesKey, ModuleSwitch{Enabled: []string{taskWorkspaceID}})
	put(settingsKey, map[string]bool{"tasks_kernel": false})
	off := taskWorkspaceEnv(t, st)
	assert(off, false)
	put(settingsKey, map[string]bool{"tasks_kernel": true})
	assert(off, false)
	on := taskWorkspaceEnv(t, st)
	if err := on.s.ensureTodosLoaded(t.Context()); err != nil {
		t.Fatal(err)
	}
	assert(on, compiled)
	st.failKey(settingsKey, errors.New("cannot read settings"))
	assert(taskWorkspaceEnv(t, st), false)
	st.failKey(settingsKey, nil)
	put(modulesKey, ModuleSwitch{Disabled: []string{taskWorkspaceID}})
	assert(on, compiled)
	assert(taskWorkspaceEnv(t, st), false)
}

func TestTaskWorkspaceOffPreservesLegacyTodos(t *testing.T) {
	st := repositorystore.New(todoTestDB(t))
	if err := st.PutSetting(t.Context(), settingsKey, map[string]bool{"tasks_kernel": true}); err != nil {
		t.Fatal(err)
	}
	e := taskWorkspaceEnv(t, st)
	item := e.create("A legacy to-do")
	path := "/api/v1/todos/" + item.ID
	e.must(http.MethodPatch, path, `{"notes":"From a legacy client"}`)
	restarted := taskWorkspaceEnv(t, st)
	if got := restarted.get(item.ID); got == nil || got.Notes != "From a legacy client" {
		t.Fatalf("legacy to-do after restart = %+v", got)
	}
	restarted.must(http.MethodDelete, path, "")
	if w := restarted.do(http.MethodGet, path, ""); w.Code != http.StatusNotFound {
		t.Fatalf("legacy to-do after deletion = %d %s, want 404", w.Code, w.Body)
	}
}
