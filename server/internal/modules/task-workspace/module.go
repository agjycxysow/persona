// Package taskworkspace serves the workspace for people coordinating multiple Agent tasks.
//
//persona:layer application
package taskworkspace

import (
	_ "embed"
	"encoding/json"
	"net/http"

	"github.com/nwverse/persona/server/internal/modapi"
)

//go:embed module.json
var manifest []byte

// Module contributes Task Workspace's capability and readiness probes.
type Module struct{}

func (Module) Info() modapi.Info {
	var info modapi.Info
	if err := json.Unmarshal(manifest, &info); err != nil {
		panic("task-workspace: module.json: " + err.Error())
	}
	return info
}

func (m Module) Register(h modapi.Host) error {
	tasks, todos := h.Tasks(), h.Todos()
	feature := m.Info().Feature
	routes := []struct {
		pattern string
		handle  http.HandlerFunc
	}{
		{"GET " + modapi.TaskWorkspacePath + "/health", func(w http.ResponseWriter, _ *http.Request) {
			if tasks == nil || todos == nil || !tasks.FleetReady() || !todos.InventoryLoaded() {
				http.Error(w, http.StatusText(http.StatusServiceUnavailable), http.StatusServiceUnavailable)
				return
			}
			w.WriteHeader(http.StatusNoContent)
		}},
		{"GET " + modapi.TaskWorkspacePath + "/capabilities", func(w http.ResponseWriter, _ *http.Request) {
			w.Header().Set("Content-Type", "application/json")
			if err := json.NewEncoder(w).Encode([]string{feature}); err != nil {
				h.Logf("write capabilities: %v", err)
			}
		}},
	}
	for _, r := range routes {
		if err := h.AddHubRoute(r.pattern, ownerRoute(r.handle)); err != nil {
			return err
		}
	}
	return nil
}

func ownerRoute(next http.HandlerFunc) http.HandlerFunc {
	return func(w http.ResponseWriter, r *http.Request) {
		if !modapi.FullDeviceRequest(r) {
			http.Error(w, http.StatusText(http.StatusForbidden), http.StatusForbidden)
			return
		}
		next(w, r)
	}
}
