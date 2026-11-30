package larkcli

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"time"

	"github.com/nwverse/persona/server/internal/connectorwire"
	adapter "github.com/nwverse/persona/server/internal/modules/lark/larkcli"
	"github.com/nwverse/persona/server/internal/proto"
)

// Taking back a message sent through lark-cli (connectorwire.Recaller,
// docs/extensions/connectors.md "Sent as the user"): only outbound assistant
// and auto-sent Inbox messages recorded under action "message_send" are
// recallable, within Lark's 24-hour recall window, using the same sender
// identity ("bot" or "user") recorded on the ledger row.

var _ connectorwire.Recaller = (*Connector)(nil)

const (
	recallActionMessageSend = "message_send"
	recallWindow            = 24 * time.Hour
)

// CanRecall reports whether action sent age ago may be recalled via lark-cli.
func (c *Connector) CanRecall(action string, age time.Duration) bool {
	return action == recallActionMessageSend && age >= 0 && age <= recallWindow
}

// Recall withdraws the sent message using `lark-cli im messages delete` under
// the explicit identity ("bot" or "user") recorded in m.Target.
func (c *Connector) Recall(ctx context.Context, m connectorwire.SentMessage) error {
	if !c.CanRecall(m.Action, 0) {
		return fmt.Errorf("%w: lark-cli only recalls message_send", connectorwire.ErrCannotRecall)
	}
	ref := proto.CleanMessageRef(m.Ref)
	if ref == "" || ref != m.Ref || !adapter.ValidMessageID(ref) {
		return fmt.Errorf("%w: invalid lark message id", connectorwire.ErrCannotRecall)
	}
	identity, err := recallIdentity(m.Target)
	if err != nil {
		return err
	}
	if c == nil || c.runner == nil {
		return fmt.Errorf("%w: lark-cli is not configured", connectorwire.ErrRecallUnavailable)
	}
	err = c.runner.DeleteMessageAs(ctx, identity, ref)
	if err == nil {
		return nil
	}
	return mapRecallError(err)
}

func recallIdentity(raw json.RawMessage) (string, error) {
	trimmed := bytes.TrimSpace(raw)
	if len(trimmed) == 0 {
		return "", fmt.Errorf("%w: missing lark recall sender identity", connectorwire.ErrCannotRecall)
	}
	if trimmed[0] != '{' {
		return "", fmt.Errorf("%w: malformed lark recall target", connectorwire.ErrCannotRecall)
	}
	var target struct {
		Identity *string `json:"identity"`
	}
	if err := json.Unmarshal(trimmed, &target); err != nil {
		return "", fmt.Errorf("%w: malformed lark recall target", connectorwire.ErrCannotRecall)
	}
	if target.Identity == nil || *target.Identity == "" {
		return "", fmt.Errorf("%w: missing lark recall sender identity", connectorwire.ErrCannotRecall)
	}
	if *target.Identity != "bot" && *target.Identity != "user" {
		return "", fmt.Errorf("%w: unsupported lark recall sender identity", connectorwire.ErrCannotRecall)
	}
	return *target.Identity, nil
}

func mapRecallError(err error) error {
	switch {
	case errors.Is(err, adapter.ErrInvalidMessageID),
		errors.Is(err, adapter.ErrInvalidIdentity),
		errors.Is(err, adapter.ErrDeleteNotRecallable):
		return fmt.Errorf("%w: %v", connectorwire.ErrCannotRecall, err)
	case errors.Is(err, adapter.ErrDeleteStartFailed):
		return fmt.Errorf("%w: %v", connectorwire.ErrRecallUnavailable, err)
	case errors.Is(err, adapter.ErrDeleteOutcomeUnknown):
		return fmt.Errorf("%w: %v", connectorwire.ErrRecallUnknown, err)
	case errors.Is(err, adapter.ErrDeleteRefused):
		return err
	}
	switch adapter.KindOf(err) {
	case adapter.KindNotInstalled, adapter.KindUnsupportedVersion,
		adapter.KindNotLoggedIn, adapter.KindExpired, adapter.KindRateLimited:
		return fmt.Errorf("%w: %v", connectorwire.ErrRecallUnavailable, err)
	case adapter.KindTimeout:
		return fmt.Errorf("%w: %v", connectorwire.ErrRecallUnknown, err)
	case adapter.KindBotNotInChat:
		return errors.New("lark-cli could not recall the message: the bot is not in this chat")
	case adapter.KindMissingPermission:
		return err
	default:
		return fmt.Errorf("%w: %v", connectorwire.ErrRecallUnknown, err)
	}
}
