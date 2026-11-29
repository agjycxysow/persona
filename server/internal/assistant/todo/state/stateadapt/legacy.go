package stateadapt

import (
	"encoding/json"
	"time"

	"github.com/nwverse/persona/server/internal/assistant/todo/state"
	"github.com/nwverse/persona/server/internal/domainkit/opt"
)

// LegacyCompletion translates the old completion columns. Seen must cover the completion round.
func LegacyCompletion(done bool, by string, seen bool, startError string) state.LegacyCompletion {
	return state.ParseLegacyCompletion(done, by, seen, startError)
}

// LegacyActivity translates the old schedule and supervision ledger. A wait is restored only from a durable round.
func LegacyActivity(someday bool, supervision, todoID, latestReview string) state.LegacyActivity {
	var observed opt.Option[state.ExecutionState]
	var r review
	if json.Unmarshal([]byte(latestReview), &r) == nil && r.Verdict == supervision && !r.At.IsZero() {
		if execution := legacyWait(todoID, r); execution != nil {
			observed = opt.Some(execution)
		}
	}
	return state.ParseLegacyActivity(someday, supervision, observed)
}

type review struct {
	At           time.Time `json:"at"`
	Verdict      string    `json:"verdict"`
	Until        time.Time `json:"until"`
	ParkEndedAt  time.Time `json:"park_ended_at"`
	RecheckAt    time.Time `json:"recheck_at"`
	HoldReleased bool      `json:"hold_released"`
	OwnerAnswer  string    `json:"owner_response"`
	Evidence     *struct {
		Kind   string `json:"kind"`
		Target string `json:"target"`
		URL    string `json:"url"`
	} `json:"evidence"`
}

func legacyWait(todoID string, r review) state.ExecutionState {
	round := r.At.Format(time.RFC3339Nano)
	switch r.Verdict {
	case "needs_user":
		if r.RecheckAt.IsZero() && !r.HoldReleased && (r.OwnerAnswer == "" || r.OwnerAnswer == "explain_first") {
			// Legacy briefing eligibility comes from the current ask, which is outside the review ledger.
			wait, _ := ownerInput("todo:decision@"+round, false)
			return wait
		}
	case "parked":
		if r.ParkEndedAt.IsZero() {
			return legacyPark(todoID+"@"+round, r)
		}
	}
	return nil
}

func legacyPark(round string, r review) state.ExecutionState {
	source, ref := "legacy_supervision", round
	var wakeAt *int64
	wake := "manual"
	if r.Evidence != nil && r.Evidence.Kind != "" && r.Evidence.Target != "" {
		source, ref = r.Evidence.Kind, r.Evidence.Target
		if r.Evidence.URL != "" {
			ref = r.Evidence.URL
		}
		wake = "on_event"
	}
	if ns := r.Until.UnixNano(); ns != 0 && time.Unix(0, ns).Equal(r.Until) {
		wake, wakeAt = "at_time", &ns
	}
	wait, _ := externalWait(source, ref, wake, wakeAt)
	return wait
}
