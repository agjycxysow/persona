package assistantwire

import (
	"encoding/json"
	"testing"
	"time"
)

func TestFeedEventKeepsWireShape(t *testing.T) {
	at := time.Date(2026, 1, 2, 3, 4, 5, 123456789, time.UTC)
	for _, tt := range []struct {
		name string
		item FeedItem
		want string
	}{
		{
			name: "notice",
			item: FeedItem{
				ID: "feed_1", Conversation: "chat", At: at, Kind: "notice", Ref: "todo_1",
				Body: json.RawMessage(`{"text":"The comparison is complete."}`),
			},
			want: `{"conversation":"chat","item":{"id":"feed_1","conversation":"chat","at":"2026-01-02T03:04:05.123456789Z","kind":"notice","ref":"todo_1","body":{"text":"The comparison is complete."}},"type":"assistant_feed"}`,
		},
		{
			name: "optional fields omitted",
			item: FeedItem{ID: "feed_1", At: at, Kind: "notice"},
			want: `{"conversation":"","item":{"id":"feed_1","conversation":"","at":"2026-01-02T03:04:05.123456789Z","kind":"notice"},"type":"assistant_feed"}`,
		},
	} {
		t.Run(tt.name, func(t *testing.T) {
			got, err := json.Marshal(FeedEvent{Conversation: tt.item.Conversation, Item: tt.item, Type: FeedItemChanged})
			if err != nil {
				t.Fatal(err)
			}
			if string(got) != tt.want {
				t.Fatalf("feed event = %s, want %s", got, tt.want)
			}
		})
	}
}
