package externalbinding_test

import (
	"strconv"
	"testing"
	"time"

	"github.com/nwverse/persona/server/internal/assistant/externalbinding"
	"github.com/nwverse/persona/server/internal/domainkit/domaintest"
	"github.com/nwverse/persona/server/internal/domainkit/opt"
)

func TestExternalRunValues(t *testing.T) {
	source := domaintest.Ok(t, externalbinding.ParseRunSource(" Workflow.Runner "))
	id := domaintest.Ok(t, externalbinding.ParseRunID(" run/AbC-1 "))
	running := domaintest.Ok(t, externalbinding.ParseRunStatus("RUNNING"))
	summary := domaintest.Ok(t, externalbinding.ParseRunSummary("  Build\n\tand test  "))
	link := domaintest.Ok(t, externalbinding.ParseRunURL("https://runner.example.com/runs/1"))
	updated := domaintest.Ok(t, externalbinding.ParseRunInstant(strconv.FormatInt(time.Date(2026, 11, 30, 8, 0, 0, 0, time.FixedZone("CST", 8*3600)).UnixNano(), 10)))
	observation := domaintest.Ok(t, externalbinding.NewRunObservation(running, opt.Some(summary), opt.Some(link), updated))
	run := domaintest.Ok(t, externalbinding.NewRun(source, id, observation))
	if !running.Active() || running.Terminal() {
		t.Fatal("running was not active-only")
	}
	if !observation.Active() || observation.Terminal() {
		t.Fatal("observation was not active-only")
	}
	again := domaintest.Ok(t, externalbinding.NewRun(source, id, observation))
	if !run.IsSameRun(again) {
		t.Fatal("same source run was not equal")
	}
	var got struct {
		active, terminal bool
		summary, url     string
	}
	run.Accept(runVisitor{visit: func(_ externalbinding.RunSource, _ externalbinding.RunID, observation externalbinding.RunObservation) {
		got.active, got.terminal = observation.Active(), observation.Terminal()
	}})
	if !got.active || got.terminal {
		t.Fatalf("run = %+v", got)
	}
}

func TestExternalRunRejectsInvalidValues(t *testing.T) {
	for _, raw := range []string{"", ".hidden", "two words"} {
		domaintest.Fails(t, externalbinding.ParseRunSource(raw))
	}
	for _, raw := range []string{"", "line\nbreak", string(make([]byte, 513))} {
		domaintest.Fails(t, externalbinding.ParseRunID(raw))
	}
	domaintest.Fails(t, externalbinding.ParseRunStatus("queued"))
	for _, raw := range []string{"", " "} {
		domaintest.Fails(t, externalbinding.ParseRunSummary(raw))
	}
	for _, raw := range []string{"", "ftp://runner.example.com/1"} {
		domaintest.Fails(t, externalbinding.ParseRunURL(raw))
	}
	domaintest.Fails(t, externalbinding.ParseRunInstant("0"))
	domaintest.Fails(t, externalbinding.ParseRunInstant("not-a-time"))
}

type runVisitor struct {
	visit func(externalbinding.RunSource, externalbinding.RunID, externalbinding.RunObservation)
}

func (v runVisitor) VisitRun(source externalbinding.RunSource, id externalbinding.RunID, observation externalbinding.RunObservation) {
	v.visit(source, id, observation)
}
