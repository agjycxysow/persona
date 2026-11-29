package assistant

import (
	"context"
	"time"

	"github.com/nwverse/persona/server/internal/i18n"
	"github.com/nwverse/persona/server/internal/proto"
)

// workAnswerFailed reports a transport failure to the responsible conversation.
// The notice carries no owner permission evidence and never resends the answer.
func (s *Service) workAnswerFailed(ix proto.Interaction, deliveryErr error) {
	ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
	defer cancel()
	to, _ := s.nonOwnerCardTarget(ctx, ix.MachineID, ix.SessionID)
	if to == "" || to == ix.SessionID {
		return
	}
	text := workT(s.lang(ctx), "answer_delivery_failed", i18n.Args{
		"card": ix.ID, "session": ix.SessionTitle, "error": clip(oneLine(deliveryErr.Error()), 300),
	})
	msg := relayMsg{OnceID: "work-answer-failed:" + ix.ID, From: workCardTool, FromTitle: ix.SessionTitle,
		Tool: workCardTool, Text: text, At: time.Now().UTC(), Internal: true}
	if _, err := s.queueRelayDurable(to, msg); err != nil {
		s.logf("work card %s: could not record delivery failure notice: %v", ix.ID, err)
		return
	}
	s.drainAfter(s.conversationMachine(ctx, to, ""), to, 0)
}
