package agentlistview

import "github.com/nwverse/persona/server/internal/domainkit/fail"

// Fail is every failure agentlistview returns. The zero Fail is nil; no operation returns it as a failure.
type Fail interface {
	fail.Fail
	agentlistviewFail()
}

// invalid is a word agentlistview does not know.
type invalid struct{ fail.Invalid }

func (invalid) agentlistviewFail() {}

// wrong is the failure for the part a word failed to name.
func wrong(code, part string) Fail {
	return invalid{fail.NewInvalid(fail.NewCode("agentlistview."+code), fail.NewPart(part))}
}
