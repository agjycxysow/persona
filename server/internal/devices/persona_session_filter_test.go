package devices

import (
	"context"
	"testing"

	"github.com/nwverse/persona/server/internal/devicewire"
	"github.com/nwverse/persona/server/internal/nodeproto"
)

type personaFilterTestStore struct{ dirsStore }

func (s personaFilterTestStore) OlderPersonaStarts(_ context.Context, machine string) ([]string, error) {
	return []string{machine + "-old-start"}, nil
}

func TestPersonaSessionFilterOverridesAllMachineDefaults(t *testing.T) {
	d, store, first, _ := dirsHub(t)
	d.opts.Store = personaFilterTestStore{dirsStore{store}}
	second := newMachine(d, MachineConfig{ID: "other", PersonaStartedSessionsOnly: true})
	if first.personaSessionFilter() || !second.personaSessionFilter() {
		t.Fatal("unset hub preference should keep the two file defaults")
	}
	for _, m := range []*Machine{first, second} {
		f := connectDirsNode(t, m)
		m.mu.Lock()
		m.info.Protocol = nodeproto.Version
		m.info.Capabilities = []string{nodeproto.PersonaStartedSessionsOnly}
		m.mu.Unlock()
		d.cfg.PersonaSessionFilter = devicewire.PersonaSessionFilterOn
		m.applyPersonaSessionFilter(t.Context())
		m.configureNode(t.Context(), m.peer, nil, true)
		d.cfg.PersonaSessionFilter = devicewire.PersonaSessionFilterOff
		m.applyPersonaSessionFilter(t.Context())
		f.mu.Lock()
		const key = "persona_started_sessions_only"
		wantOlder := `["` + m.cfg.ID + `-old-start"]`
		if len(f.configure) != 3 || string(f.configure[0][key]) != "true" || string(f.configure[0]["older_persona_starts"]) != wantOlder ||
			string(f.configure[1][key]) != "true" || string(f.configure[2][key]) != "false" {
			t.Errorf("%s live and reconnect configurations = %v", m.cfg.ID, f.configure)
		}
		f.mu.Unlock()
	}
}
