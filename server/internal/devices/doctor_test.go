package devices

import (
	"context"
	"encoding/json"
	"testing"

	"github.com/nwverse/persona/server/internal/devicewire"
	"github.com/nwverse/persona/server/internal/i18n"
)

func TestEnrichDoctorAppendsManagerChecks(t *testing.T) {
	var gotMachine string
	var gotLang i18n.Lang
	var gotFix bool
	calls := 0

	d := New(Options{
		DoctorChecks: func(_ context.Context, machine string, lang i18n.Lang, fix bool) []devicewire.DoctorCheck {
			calls++
			gotMachine, gotLang, gotFix = machine, lang, fix
			return []devicewire.DoctorCheck{{
				Name:   "execution-channels",
				Status: devicewire.DoctorStatusWarn,
				Detail: "mismatch found",
				Hint:   "refresh launchers",
				Items:  nil,
			}}
		},
	})
	m := &Machine{cfg: MachineConfig{ID: "box"}, d: d}

	base := json.RawMessage(`{"ok":true,"dir":"/home/me/.persona","checks":[{"name":"node.sock","status":"ok","state":"","detail":"Answered","hint":"","items":[]}],"fixed":[]}`)

	// Internal readiness probe (preflight=false) must skip manager checks.
	out := m.enrichDoctor(context.Background(), "node.doctor", json.RawMessage(`{"preflight":false}`), base)
	if calls != 0 || string(out) != string(base) {
		t.Fatalf("preflight=false called=%d out=%s", calls, out)
	}

	// Regular node.doctor appends manager check, preserves locale, and normalizes nil items to [].
	out = m.enrichDoctor(context.Background(), "node.doctor", json.RawMessage(`{"locale":"en"}`), base)
	if calls != 1 || gotMachine != "box" || gotLang != i18n.En || gotFix {
		t.Fatalf("doctor hook args = machine:%q lang:%q fix:%v calls:%d", gotMachine, gotLang, gotFix, calls)
	}
	var rep struct {
		OK     bool                     `json:"ok"`
		Checks []devicewire.DoctorCheck `json:"checks"`
	}
	if err := json.Unmarshal(out, &rep); err != nil {
		t.Fatal(err)
	}
	if !rep.OK || len(rep.Checks) != 2 {
		t.Fatalf("report = %+v", rep)
	}
	last := rep.Checks[1]
	if last.Name != "execution-channels" || last.Status != devicewire.DoctorStatusWarn || last.Items == nil {
		t.Fatalf("appended check = %+v", last)
	}

	// node.doctor.fix sets fix=true, and a fail check flips report.ok to false.
	d.opts.DoctorChecks = func(_ context.Context, machine string, lang i18n.Lang, fix bool) []devicewire.DoctorCheck {
		gotMachine, gotLang, gotFix = machine, lang, fix
		return []devicewire.DoctorCheck{{Name: "execution-channels", Status: devicewire.DoctorStatusFail, Detail: "broken", Items: []string{"claude"}}}
	}
	out = m.enrichDoctor(context.Background(), "node.doctor.fix", json.RawMessage(`{}`), base)
	if gotLang != i18n.Default || !gotFix {
		t.Fatalf("fix hook args = lang:%q fix:%v", gotLang, gotFix)
	}
	if err := json.Unmarshal(out, &rep); err != nil {
		t.Fatal(err)
	}
	if rep.OK || len(rep.Checks) != 2 || rep.Checks[1].Status != devicewire.DoctorStatusFail {
		t.Fatalf("fail report = %+v", rep)
	}
}
