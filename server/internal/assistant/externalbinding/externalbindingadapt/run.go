package externalbindingadapt

import (
	"errors"
	"net/url"
	"strconv"
	"time"

	"github.com/nwverse/persona/server/internal/assistant/externalbinding"
	"github.com/nwverse/persona/server/internal/assistantwire"
	"github.com/nwverse/persona/server/internal/domainkit/opt"
)

// ExternalRun validates and normalizes a generic external-run binding.
func ExternalRun(in assistantwire.TodoExternalRun) (assistantwire.TodoExternalRun, error) {
	source, err := unpack(externalbinding.ParseRunSource(in.Source))
	if err != nil {
		return assistantwire.TodoExternalRun{}, err
	}
	id, err := unpack(externalbinding.ParseRunID(string(in.RunID)))
	if err != nil {
		return assistantwire.TodoExternalRun{}, err
	}
	status, err := unpack(externalbinding.ParseRunStatus(string(in.Status)))
	if err != nil {
		return assistantwire.TodoExternalRun{}, err
	}
	summary := opt.None[externalbinding.RunSummary]()
	if in.Summary != "" {
		value, err := unpack(externalbinding.ParseRunSummary(in.Summary))
		if err != nil {
			return assistantwire.TodoExternalRun{}, err
		}
		summary = opt.Some(value)
	}
	link := opt.None[externalbinding.RunURL]()
	if in.URL != "" {
		if err := validateRunURL(in.URL); err != nil {
			return assistantwire.TodoExternalRun{}, err
		}
		value, err := unpack(externalbinding.ParseRunURL(in.URL))
		if err != nil {
			return assistantwire.TodoExternalRun{}, err
		}
		link = opt.Some(value)
	}
	if in.UpdatedAt.IsZero() {
		return assistantwire.TodoExternalRun{}, errors.New("invalid external source updatedAt")
	}
	updated, err := unpack(externalbinding.ParseRunInstant(strconv.FormatInt(in.UpdatedAt.UnixNano(), 10)))
	if err != nil {
		return assistantwire.TodoExternalRun{}, err
	}
	observation, err := unpack(externalbinding.NewRunObservation(status, summary, link, updated))
	if err != nil {
		return assistantwire.TodoExternalRun{}, err
	}
	run, err := unpack(externalbinding.NewRun(source, id, observation))
	if err != nil {
		return assistantwire.TodoExternalRun{}, err
	}
	var reader runReader
	run.Accept(&reader)
	return reader.run, nil
}

func validateRunURL(raw string) error {
	u, err := url.Parse(raw)
	if err != nil || (u.Scheme != "http" && u.Scheme != "https") || u.Host == "" || u.User != nil || u.Fragment != "" {
		return errors.New("invalid external source url")
	}
	return nil
}

type runReader struct {
	run assistantwire.TodoExternalRun
}

func (r *runReader) VisitRun(source externalbinding.RunSource, id externalbinding.RunID, observation externalbinding.RunObservation) {
	r.run.Source, r.run.RunID = source.Wire(), assistantwire.TodoExternalRunID(id.Wire())
	observation.Accept(r)
}

func (r *runReader) VisitObservation(status externalbinding.RunStatus, summary opt.Option[externalbinding.RunSummary],
	link opt.Option[externalbinding.RunURL], updated externalbinding.RunInstant) {
	r.run.Status = assistantwire.TodoExternalRunStatus(status.Wire())
	r.run.Summary = opt.Fold(summary, externalbinding.RunSummary.Wire, func() string { return "" })
	r.run.URL = opt.Fold(link, externalbinding.RunURL.Wire, func() string { return "" })
	r.run.UpdatedAt = timeFromUnixNano(updated.Wire())
}

func timeFromUnixNano(nanos int64) time.Time { return time.Unix(0, nanos).UTC() }
