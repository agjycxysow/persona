package devices

import (
	"context"
	"time"

	"github.com/nwverse/persona/server/internal/devicewire"
	"github.com/nwverse/persona/server/internal/nodeproto"
	"github.com/nwverse/persona/server/internal/rpc"
)

func (m *Machine) personaSessionFilter() bool {
	switch m.d.config().PersonaSessionFilter {
	case devicewire.PersonaSessionFilterOn:
		return true
	case devicewire.PersonaSessionFilterOff:
		return false
	default:
		return m.cfg.PersonaStartedSessionsOnly
	}
}

func (m *Machine) olderPersonaStarts(ctx context.Context) ([]string, error) {
	if store, ok := m.d.opts.Store.(interface {
		OlderPersonaStarts(context.Context, string) ([]string, error)
	}); ok {
		return store.OlderPersonaStarts(ctx, m.cfg.ID)
	}
	return nil, nil
}

func (m *Machine) configureWithPersonaSessionFilter(ctx context.Context, peer *rpc.Peer, params map[string]any) {
	m.personaFilterMu.Lock()
	defer m.personaFilterMu.Unlock()
	m.mu.Lock()
	supported := nodeHas(m.info, nodeproto.PersonaStartedSessionsOnly)
	m.mu.Unlock()
	on := m.personaSessionFilter()
	if supported {
		params["persona_started_sessions_only"] = on
	} else if on {
		m.d.logf("[%s] update the node to show only sessions started by Persona", m.cfg.ID)
	}
	_ = peer.Call(ctx, nodeproto.MethodConfigure, params, nil)
}

func (m *Machine) applyPersonaSessionFilter(ctx context.Context) {
	m.personaFilterMu.Lock()
	defer m.personaFilterMu.Unlock()
	m.mu.Lock()
	peer, online := m.peer, m.online
	supported := nodeHas(m.info, nodeproto.PersonaStartedSessionsOnly)
	m.mu.Unlock()
	if !online || peer == nil || !supported {
		return // configured on connect, once the computer supports the policy
	}
	ctx, cancel := context.WithTimeout(ctx, 10*time.Second)
	defer cancel()
	on := m.personaSessionFilter()
	params := map[string]any{"persona_started_sessions_only": on}
	if on {
		ids, err := m.olderPersonaStarts(ctx)
		if err != nil {
			m.d.logf("[%s] load Persona session origins: %v", m.cfg.ID, err)
			return
		}
		params["older_persona_starts"] = ids
	}
	if err := peer.Call(ctx, nodeproto.MethodConfigure, params, nil); err != nil {
		m.d.logf("[%s] apply Persona session filter: %v", m.cfg.ID, err)
	}
}
