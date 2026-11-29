package assistant

import "errors"

// acceptOpenDecisionError protects the current owner request for a task with a declared contract.
// Review prose and Agent reports are evaluated by the supervisor.
func (s *Service) acceptOpenDecisionError(t Todo) error {
	if t.Supervision == nil || len(t.Supervision.DoneWhen) == 0 {
		return nil
	}
	brief, _ := s.committedBriefOfTodo(t.ID)
	if !brief.workModeDeclared() && !brief.CompletionModeNow.Valid() {
		return nil
	}
	a, readable, ok := s.askCopyReadable(t.ID)
	if !readable {
		return errors.New("bare accepted refused: the owner request ledger could not be read. Retry the review")
	}
	if ok && a.AcceptedAt.IsZero() && !acceptAskStale(&a, t) && !acceptAskEnded(&a, t) {
		return errors.New("bare accepted refused: the owner request is still open. Resolve it or withdraw an unneeded decision before accepting")
	}
	return nil
}
