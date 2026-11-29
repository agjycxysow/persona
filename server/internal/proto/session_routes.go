package proto

import (
	"slices"
	"time"
)

// SessionRouteKind names which Persona-side path reaches a session (#12604).
type SessionRouteKind string

// SessionRouteID identifies one candidate route within its SessionRouteKind (#12604).
type SessionRouteID string

// SessionRoute kind values reported on Session.Routes (#12604).
const (
	SessionRouteRuntime   SessionRouteKind = "runtime"
	SessionRouteAppServer SessionRouteKind = "app_server"
	SessionRouteTerminal  SessionRouteKind = "terminal"
)

// SessionRoute describes one Persona-side route on a computer that can reach a session (#12604).
// Stored in SessionHierarchy so ordinary single-route rows add zero bytes to Session's size class
// (TestSessionFitsItsSizeClass); encoded as the top-level "routes" key only when more than one route exists.
type SessionRoute struct {
	Kind       SessionRouteKind `json:"kind"`
	ID         SessionRouteID   `json:"id"`
	Live       bool             `json:"live"`
	Loaded     bool             `json:"loaded,omitempty"`
	Joined     bool             `json:"joined,omitempty"`
	LastActive time.Time        `json:"last_active,omitzero"`
}

// SameSessionRoutes reports whether a and b describe the same ordered session route candidates.
func SameSessionRoutes(a, b []SessionRoute) bool {
	return slices.EqualFunc(a, b, func(x, y SessionRoute) bool {
		return x.Kind == y.Kind && x.ID == y.ID && x.Live == y.Live &&
			x.Loaded == y.Loaded && x.Joined == y.Joined && x.LastActive.Equal(y.LastActive)
	})
}

// Routes returns the Persona-side route candidates attached to this row, or nil for single-route rows.
// Shared with the row's other copies: not to be mutated in place.
func (s *Session) Routes() []SessionRoute {
	if s.Hierarchy == nil {
		return nil
	}
	return s.Hierarchy.Routes
}

// SetRoutes replaces the row's candidate routes without mutating other copies of the row.
// An empty slice clears the field so single-route rows omit "routes" on the wire.
func (s *Session) SetRoutes(routes []SessionRoute) {
	if SameSessionRoutes(s.Routes(), routes) {
		return
	}
	h := s.hierarchy()
	if len(routes) == 0 {
		h.Routes = nil
	} else {
		h.Routes = slices.Clone(routes)
	}
	s.setHierarchy(h)
}
