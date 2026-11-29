package extension

import (
	"slices"
	"strings"
	"testing"

	"github.com/nwverse/persona/sdk/go/wire"
)

func TestManifestAuthFlows(t *testing.T) {
	t.Run("default flows", func(t *testing.T) {
		m, err := Parse(with(t, func(m map[string]any) {
			m["auth"] = map[string]any{"title": "Example"}
		}))
		if err != nil {
			t.Fatal(err)
		}
		if got := m.Auth.EffectiveFlows(); !slices.Equal(got, []wire.AuthMode{wire.AuthModeSteps}) {
			t.Fatalf("EffectiveFlows = %v, want [steps]", got)
		}
		if !m.Auth.SupportsFlow(wire.AuthModeSteps) || m.Auth.SupportsFlow(wire.AuthModeLoopbackOauth) {
			t.Fatalf("SupportsFlow mismatch: %+v", m.Auth)
		}
	})

	t.Run("explicit loopback and steps", func(t *testing.T) {
		m, err := Parse(with(t, func(m map[string]any) {
			m["auth"] = map[string]any{"title": "Example", "flows": []string{"loopback_oauth", "steps"}}
		}))
		if err != nil {
			t.Fatal(err)
		}
		if got := m.Auth.EffectiveFlows(); !slices.Equal(got, []wire.AuthMode{wire.AuthModeLoopbackOauth, wire.AuthModeSteps}) {
			t.Fatalf("EffectiveFlows = %v", got)
		}
		if !m.Auth.SupportsFlow(wire.AuthModeLoopbackOauth) || !m.Auth.SupportsFlow(wire.AuthModeSteps) {
			t.Fatalf("SupportsFlow mismatch: %+v", m.Auth)
		}
	})

	for _, tc := range []struct {
		name  string
		flows any
		want  string
	}{
		{"empty slice", []string{}, "auth.flows"},
		{"unknown flow", []string{"device"}, "unknown flow"},
		{"duplicate flow", []string{"steps", "steps"}, "duplicate flow"},
	} {
		t.Run(tc.name, func(t *testing.T) {
			_, err := Parse(with(t, func(m map[string]any) {
				m["auth"] = map[string]any{"title": "Example", "flows": tc.flows}
			}))
			if err == nil || !strings.Contains(err.Error(), tc.want) {
				t.Fatalf("err = %v, want substring %q", err, tc.want)
			}
		})
	}
}
