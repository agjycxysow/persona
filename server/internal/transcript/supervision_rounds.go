package transcript

import (
	"slices"
	"strings"
	"time"

	"github.com/nwverse/persona/server/internal/assistantwire"
	"github.com/nwverse/persona/server/internal/prompts"
	"github.com/nwverse/persona/server/internal/proto"
)

// SupervisionRoundVisibility is one input round's user-visibility disposition.
// Silent is true only for a supervision round with a successful, paired silent
// supervision_finish and no explicit user promotion. End is display metadata for
// seen_at comparison; it never participates in the classification.
type SupervisionRoundVisibility struct {
	StartSeq int
	End      time.Time
	Silent   bool
	Closed   bool // the runtime closed this round; a trailing input, reply or tool call means still live
}

// SupervisionRoundVisibilities splits items at genuine input boundaries and
// applies the same paired tool/result rules as FoldWork. A partial prefix before
// the first input is ignored: a paged reader must fetch the preceding page
// rather than guessing which round it belongs to.
func SupervisionRoundVisibilities(items []proto.Item) []SupervisionRoundVisibility {
	rounds := supervisionRounds(items)
	out := make([]SupervisionRoundVisibility, 0, len(rounds))
	for _, round := range rounds {
		v := SupervisionRoundVisibility{StartSeq: round[0].Seq, Silent: CompletedSilentSupervisionRound(round), Closed: supervisionRoundClosed(round)}
		for _, it := range round {
			if it.TS.After(v.End) {
				v.End = it.TS
			}
			if it.Fold != nil && it.Fold.Until.After(v.End) {
				v.End = it.Fold.Until
			}
		}
		out = append(out, v)
	}
	return out
}

func supervisionRounds(items []proto.Item) [][]proto.Item {
	var starts []int
	for i := range items {
		if !supervisionRoundInput(items, i) {
			continue
		}
		starts = append(starts, i)
	}
	rounds := make([][]proto.Item, 0, len(starts))
	for i, start := range starts {
		end := len(items)
		if i+1 < len(starts) {
			end = starts[i+1]
		}
		rounds = append(rounds, items[start:end])
	}
	return rounds
}

// AssistantReplyDelivery checks persisted turns for a completed, visible final reply. The timestamp
// belongs to the reply itself. A tool result or the later end marker alone cannot prove delivery.
// supervising reports a current supervision round opened after the cutoff and still able to deliver.
func AssistantReplyDelivery(items []proto.Item, after time.Time, foldRoutineRelay bool) (visible, supervising bool) {
	rounds := supervisionRounds(items)
	for i, round := range slices.Backward(rounds) {
		if CompletedSilentSupervisionRound(round) {
			continue
		}
		source := prompts.ItemSource(round[0])
		if !supervisionRoundClosed(round) {
			if i == len(rounds)-1 && source != nil && source.Kind == proto.SourceSupervision && round[0].TS.After(after) {
				supervising = true
			}
			continue
		}
		if foldRoutineRelay && source != nil && source.Kind == proto.SourceConversation && !promotedSupervisionRound(round, pairedToolUses(round)) {
			continue
		}
		if finalAssistantReplyAt(round).After(after) {
			return true, supervising
		}
	}
	return false, supervising
}

func finalAssistantReplyAt(round []proto.Item) time.Time {
	for _, it := range slices.Backward(round[1:]) {
		switch {
		case it.IsError || it.ModelRefusal != nil || it.Kind == proto.KindNotice && it.Text == InterruptedNotice:
			return time.Time{}
		case it.Kind == proto.KindToolUse || it.Kind == proto.KindThinking || it.Kind == proto.KindFold:
			return time.Time{} // older runtimes also emit ordinary text before their next tool
		case it.Role == "assistant" && it.Kind == proto.KindText:
			if it.Narration || it.CodexHeartbeatQuiet || strings.TrimSpace(it.Text) == "" ||
				it.FullSize == 0 && ReplyPlaceholder(it.Text) || assistantwire.CutOff(it.Text) {
				return time.Time{}
			}
			return it.TS
		}
	}
	return time.Time{}
}

func supervisionRoundInput(items []proto.Item, i int) bool {
	it := items[i]
	if it.Role != "user" || it.ToolUseID != "" {
		return false
	}
	if it.Kind == proto.KindImage {
		return i == 0 || it.Seq != items[i-1].Seq
	}
	return it.Kind == proto.KindText || it.Wake
}

// supervisionRoundClosed follows the runtime's own end record, not a timestamp
// or a finished-looking tool receipt. Anything written after that record belongs
// to a later, still-open stretch of work.
func supervisionRoundClosed(round []proto.Item) bool {
	for i := len(round) - 1; i >= 0; i-- {
		it := round[i]
		switch {
		case it.Kind == "turn_duration":
			return true
		case it.Kind == proto.KindNotice && it.Text == InterruptedNotice:
			return true
		case it.Kind == proto.KindText, it.Kind == proto.KindToolUse, it.Kind == proto.KindToolResult, it.Kind == proto.KindThinking,
			it.Kind == proto.KindImage, it.Role == "user", it.Wake, it.Task != nil, it.Injected != nil:
			return false
		}
	}
	return false
}
