package externalbinding

import (
	"strconv"
	"strings"

	"github.com/nwverse/persona/server/internal/domainkit/defect"
	"github.com/nwverse/persona/server/internal/domainkit/opt"
	"github.com/nwverse/persona/server/internal/domainkit/outcome"
)

// RunSource names the system a run belongs to. The zero RunSource is no source.
type RunSource struct{ runSource string }

// ParseRunSource gives a stable lowercase source slug one spelling.
func ParseRunSource(raw string) (out outcome.Of[RunSource, Fail]) {
	source := strings.ToLower(strings.TrimSpace(raw))
	if !validName(source) {
		return out.Err(wrong("run.source.invalid", "source"))
	}
	return out.Ok(RunSource{runSource: source})
}

// Wire is the source as the wire carries it. Adapters only.
func (s RunSource) Wire() string { return s.runSource }

// RunID identifies one run within its source. The zero RunID is no run.
type RunID struct{ runID string }

// ParseRunID validates an opaque, case-sensitive run identifier.
func ParseRunID(raw string) (out outcome.Of[RunID, Fail]) {
	id := strings.TrimSpace(raw)
	if !validText(id, 512) {
		return out.Err(wrong("run.id.invalid", "runID"))
	}
	return out.Ok(RunID{runID: id})
}

// Wire is the identifier as the wire carries it. Adapters only.
func (i RunID) Wire() string { return i.runID }

// RunStatus is an external run's observed state. The zero RunStatus is no state.
type RunStatus struct{ runStatus string }

func RunStatusRunning() RunStatus   { return RunStatus{runStatus: "running"} }
func RunStatusWaiting() RunStatus   { return RunStatus{runStatus: "waiting"} }
func RunStatusDone() RunStatus      { return RunStatus{runStatus: "done"} }
func RunStatusFailed() RunStatus    { return RunStatus{runStatus: "failed"} }
func RunStatusCancelled() RunStatus { return RunStatus{runStatus: "cancelled"} }

// ParseRunStatus recognizes a run's state.
func ParseRunStatus(raw string) (out outcome.Of[RunStatus, Fail]) {
	switch strings.ToLower(strings.TrimSpace(raw)) {
	case "running":
		return out.Ok(RunStatusRunning())
	case "waiting":
		return out.Ok(RunStatusWaiting())
	case "done":
		return out.Ok(RunStatusDone())
	case "failed":
		return out.Ok(RunStatusFailed())
	case "cancelled":
		return out.Ok(RunStatusCancelled())
	default:
		return out.Err(wrong("run.status.invalid", "status"))
	}
}

// Active reports whether the run is still working or waiting.
func (s RunStatus) Active() bool {
	s.known("externalbinding.RunStatus.Active")
	return s == RunStatusRunning() || s == RunStatusWaiting()
}

// Terminal reports whether the run has ended.
func (s RunStatus) Terminal() bool {
	s.known("externalbinding.RunStatus.Terminal")
	return s == RunStatusDone() || s == RunStatusFailed() || s == RunStatusCancelled()
}

// Wire is the status as the wire carries it. Adapters only.
func (s RunStatus) Wire() string { return s.runStatus }

func (s RunStatus) known(op string) {
	if s == (RunStatus{}) {
		defect.Raise(op, "the zero RunStatus")
	}
}

// RunSummary is one line of context from a run. The zero RunSummary is no summary.
type RunSummary struct{ runSummary string }

// ParseRunSummary normalizes optional display context to one line.
func ParseRunSummary(raw string) (out outcome.Of[RunSummary, Fail]) {
	summary := strings.Join(strings.Fields(raw), " ")
	if !validText(summary, 1000) {
		return out.Err(wrong("run.summary.invalid", "summary"))
	}
	return out.Ok(RunSummary{runSummary: summary})
}

// Wire is the summary as the wire carries it. Adapters only.
func (s RunSummary) Wire() string { return s.runSummary }

// RunURL is a link to inspect a run. The zero RunURL is no link.
type RunURL struct{ runURL string }

// ParseRunURL accepts an HTTP(S) URL. The adapter validates its parsed form before it calls this.
func ParseRunURL(raw string) (out outcome.Of[RunURL, Fail]) {
	text := strings.TrimSpace(raw)
	lower := strings.ToLower(text)
	if !validText(text, 2048) || !strings.HasPrefix(lower, "http://") && !strings.HasPrefix(lower, "https://") {
		return out.Err(wrong("run.url.invalid", "url"))
	}
	return out.Ok(RunURL{runURL: text})
}

// Wire is the URL as the wire carries it. Adapters only.
func (u RunURL) Wire() string { return u.runURL }

// RunInstant is when a run's reported state changed, in Unix nanoseconds. The zero RunInstant is no time.
type RunInstant struct{ runInstant int64 }

// ParseRunInstant validates the absolute Unix-nanosecond time a runner reported.
func ParseRunInstant(raw string) (out outcome.Of[RunInstant, Fail]) {
	unixNano, err := strconv.ParseInt(strings.TrimSpace(raw), 10, 64)
	if err != nil || unixNano == 0 {
		return out.Err(wrong("run.updated_at.invalid", "updatedAt"))
	}
	return out.Ok(RunInstant{runInstant: unixNano})
}

// Wire is the time as the wire carries it. Adapters only.
func (i RunInstant) Wire() int64 { return i.runInstant }

// RunObservation is a run's state and optional context. The zero RunObservation is no observation.
type RunObservation struct {
	status  RunStatus
	summary opt.Option[RunSummary]
	url     opt.Option[RunURL]
	updated RunInstant
}

// NewRunObservation creates a validated observation.
func NewRunObservation(status RunStatus, summary opt.Option[RunSummary], link opt.Option[RunURL], updated RunInstant) (out outcome.Of[RunObservation, Fail]) {
	if status == (RunStatus{}) {
		return out.Err(wrong("run.status.invalid", "status"))
	}
	if updated == (RunInstant{}) {
		return out.Err(wrong("run.updated_at.invalid", "updatedAt"))
	}
	if opt.Fold(summary, func(s RunSummary) bool { return s == (RunSummary{}) }, func() bool { return false }) {
		return out.Err(wrong("run.summary.invalid", "summary"))
	}
	if opt.Fold(link, func(u RunURL) bool { return u == (RunURL{}) }, func() bool { return false }) {
		return out.Err(wrong("run.url.invalid", "url"))
	}
	return out.Ok(RunObservation{status: status, summary: summary, url: link, updated: updated})
}

// Active reports whether the observed run is still working or waiting.
func (o RunObservation) Active() bool {
	o.known("externalbinding.RunObservation.Active")
	return o.status.Active()
}

// Terminal reports whether the observed run has ended.
func (o RunObservation) Terminal() bool {
	o.known("externalbinding.RunObservation.Terminal")
	return o.status.Terminal()
}

// RunObservationVisitor is told a run's state and optional context.
type RunObservationVisitor interface {
	VisitObservation(RunStatus, opt.Option[RunSummary], opt.Option[RunURL], RunInstant)
}

// Accept tells v the run's state and optional context.
func (o RunObservation) Accept(v RunObservationVisitor) {
	o.known("externalbinding.RunObservation.Accept")
	v.VisitObservation(o.status, o.summary, o.url, o.updated)
}

func (o RunObservation) known(op string) {
	if o == (RunObservation{}) {
		defect.Raise(op, "the zero RunObservation")
	}
}

// Run binds one external run to its observed state. The zero Run is no run.
type Run struct {
	source      RunSource
	id          RunID
	observation RunObservation
}

// NewRun creates a validated external run.
func NewRun(source RunSource, id RunID, observation RunObservation) (out outcome.Of[Run, Fail]) {
	if source == (RunSource{}) {
		return out.Err(wrong("run.source.invalid", "source"))
	}
	if id == (RunID{}) {
		return out.Err(wrong("run.id.invalid", "runID"))
	}
	if observation == (RunObservation{}) {
		return out.Err(wrong("run.status.invalid", "status"))
	}
	return out.Ok(Run{source: source, id: id, observation: observation})
}

// IsSameRun reports whether r and other name the same source run.
func (r Run) IsSameRun(other Run) bool {
	r.known("externalbinding.Run.IsSameRun")
	other.known("externalbinding.Run.IsSameRun")
	return r.source == other.source && r.id == other.id
}

// RunVisitor is told every field of an external run.
type RunVisitor interface {
	VisitRun(RunSource, RunID, RunObservation)
}

// Accept tells v the run's identity, state and optional context.
func (r Run) Accept(v RunVisitor) {
	r.known("externalbinding.Run.Accept")
	v.VisitRun(r.source, r.id, r.observation)
}

func (r Run) known(op string) {
	if r == (Run{}) {
		defect.Raise(op, "the zero Run")
	}
}
