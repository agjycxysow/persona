package assistantwire

import (
	"encoding/json"
	"time"
)

// FeedItem is one item the hub inserted into an assistant conversation. Clients merge it with the transcript by At.
type FeedItem struct {
	ID           string          `json:"id"`
	Conversation string          `json:"conversation"`
	At           time.Time       `json:"at"`
	Kind         string          `json:"kind"`
	Ref          string          `json:"ref,omitempty"`
	Body         json.RawMessage `json:"body,omitempty"`
}

// FeedEventType identifies a conversation feed broadcast.
type FeedEventType string

const FeedItemChanged FeedEventType = "assistant_feed"

// FeedEvent carries an inserted or updated item to the clients watching a conversation.
type FeedEvent struct {
	Conversation string        `json:"conversation"`
	Item         FeedItem      `json:"item"`
	Type         FeedEventType `json:"type"`
}
