package externalbindingadapt_test

import (
	"testing"
	"time"

	"github.com/nwverse/persona/server/internal/assistant/externalbinding/externalbindingadapt"
	"github.com/nwverse/persona/server/internal/assistantwire"
)

func TestExternalRunNormalizes(t *testing.T) {
	at := time.Date(2026, 11, 30, 8, 0, 0, 0, time.FixedZone("CST", 8*3600))
	got, err := externalbindingadapt.ExternalRun(assistantwire.TodoExternalRun{
		Source: " Workflow.Runner ", RunID: " run/AbC-1 ", Status: "RUNNING",
		Summary: " Build\n\tand test ", URL: "https://runner.example.com/runs/1", UpdatedAt: at,
	})
	if err != nil {
		t.Fatal(err)
	}
	want := assistantwire.TodoExternalRun{
		Source: "workflow.runner", RunID: "run/AbC-1", Status: assistantwire.TodoExternalRunStatusRunning,
		Summary: "Build and test", URL: "https://runner.example.com/runs/1", UpdatedAt: at.UTC(),
	}
	if got != want {
		t.Fatalf("run = %+v, want %+v", got, want)
	}
}

func TestExternalRunRejectsUnsafeOrUnknownValues(t *testing.T) {
	at := time.Date(2026, 11, 30, 8, 0, 0, 0, time.UTC)
	for _, run := range []assistantwire.TodoExternalRun{
		{Source: ".bad", RunID: "r", Status: assistantwire.TodoExternalRunStatusRunning, UpdatedAt: at},
		{Source: "workflow", RunID: "", Status: assistantwire.TodoExternalRunStatusRunning, UpdatedAt: at},
		{Source: "workflow", RunID: "r", Status: "queued", UpdatedAt: at},
		{Source: "workflow", RunID: "r", Status: assistantwire.TodoExternalRunStatusRunning},
		{Source: "workflow", RunID: "r", Status: assistantwire.TodoExternalRunStatusRunning, URL: "https://user@runner.example.com/runs/1", UpdatedAt: at},
		{Source: "workflow", RunID: "r", Status: assistantwire.TodoExternalRunStatusRunning, URL: "https://runner.example.com/runs/1#part", UpdatedAt: at},
	} {
		if _, err := externalbindingadapt.ExternalRun(run); err == nil {
			t.Errorf("accepted %+v", run)
		}
	}
}
