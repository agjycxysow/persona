package assistant

import (
	"strings"

	"github.com/nwverse/persona/server/internal/i18n"
	"github.com/nwverse/persona/server/internal/lazyre"
	"github.com/nwverse/persona/server/internal/proto"
)

// A runtime step desync (proto.TurnErrorRuntimeStepDesync, #18239): the agent runtime cancelled the turn's own queued
// tool steps and then failed on them (agy 1.5.19 when another agy process revives the running conversation). The
// runtime sets the code only when it did not cancel the turn itself and the error follows the turn's last input, so
// the word CANCELED in the text is not a cancel by anyone: the structured code goes ahead of modelretry.Permanent.
// The manager continues it once per input (docs/assistant/agent-work.md "Runtime step desync").

// desyncError is the start of the runtime's own words for it (Work.Wait keeps them, clipped).
var desyncError = lazyre.New(`^agent executor error: expected pending tool step at index \d+, got status CORTEX_STEP_STATUS_CANCELL?ED\b`)

// desyncNotRun is the names of the tool steps that did not run, as the runtime appends them to the error: names only.
var desyncNotRun = lazyre.New(`\(not run: ([\w.:-]{1,80}(?:, [\w.:-]{1,80}){0,7})\)$`)

// runtimeStepDesync: c's turn ended in a runtime step desync its runtime vouches for.
func runtimeStepDesync(c proto.Session) bool {
	return c.TurnErrorCode == proto.TurnErrorRuntimeStepDesync && c.TurnErrorKind == proto.TurnErrorTransient &&
		desyncError.MatchString(strings.TrimSpace(c.TurnError))
}

// desyncTools: the tool names the runtime listed as not run, nil when it listed none.
func desyncTools(text string) []string {
	m := desyncNotRun.FindStringSubmatch(strings.TrimSpace(text))
	if m == nil {
		return nil
	}
	return strings.Split(m[1], ", ")
}

// desyncRetryAllowed: a runtime step desync is continued once per input. retries counts the continues sent since
// (carryCounts carries it only from a desync turn, and a stop resets it: the next turn can only come from an input).
func desyncRetryAllowed(c proto.Session, retries int) bool {
	return !runtimeStepDesync(c) || retries < 1
}

// desyncCarries: a desync turn carries the continue count only from a desync turn before it, so earlier transient
// errors of another kind do not use up its one continue.
func desyncCarries(c proto.Session, lastWait string) bool {
	return !runtimeStepDesync(c) || desyncError.MatchString(strings.TrimSpace(lastWait))
}

func desyncStoppedLine(l i18n.Lang, errText string) string {
	return clip(oneLine(workT(l, "runtime_step_desync_stopped", i18n.Args{"error": errText})), 120)
}
