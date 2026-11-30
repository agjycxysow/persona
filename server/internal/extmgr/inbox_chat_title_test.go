package extmgr

import (
	"context"
	"encoding/json"
	"errors"
	"testing"

	"github.com/nwverse/persona/server/internal/assistantwire"
	"github.com/nwverse/persona/server/internal/connector"
)

type chatTitleStubConnector struct {
	id    string
	proxy bool
	title string
	err   error
	calls int
}

func (c *chatTitleStubConnector) ID() string   { return c.id }
func (c *chatTitleStubConnector) Name() string { return "Stub" }
func (c *chatTitleStubConnector) Manifest() connector.Manifest {
	return connector.Manifest{Proxy: c.proxy}
}
func (c *chatTitleStubConnector) ChatTitle(_ context.Context, _ string) (string, error) {
	c.calls++
	return c.title, c.err
}

func TestInboxChatTitleAppCall(t *testing.T) {
	reg := connector.NewRegistry(nil)
	disabled := &chatTitleStubConnector{id: "disabled", title: "Should Not Run"}
	if err := reg.Add(&chatTitleStubConnector{id: "larkcli", title: "  Example Room  "}); err != nil {
		t.Fatal(err)
	}
	if err := reg.Add(disabled); err != nil {
		t.Fatal(err)
	}
	if err := reg.SetEnabled("disabled", false); err != nil {
		t.Fatal(err)
	}
	if err := reg.Add(&chatTitleStubConnector{id: "proxied", proxy: true, title: "Should Not Expose"}); err != nil {
		t.Fatal(err)
	}
	if err := reg.Add(&chatTitleStubConnector{id: "failing", err: errors.New("boom")}); err != nil {
		t.Fatal(err)
	}
	m := &Manager{connectors: reg}

	call := func(source string) assistantwire.InboxChatTitleResult {
		t.Helper()
		params, _ := json.Marshal(assistantwire.InboxChatTitleParams{Source: source, Target: "oc_example_group"})
		raw, ok, err := m.inboxAppCall(context.Background(), assistantwire.AppCall{
			AppID: assistantwire.AppInbox, Method: assistantwire.InboxChatTitle, Params: params,
		})
		if err != nil || !ok {
			t.Fatalf("inboxAppCall(%s): ok=%v err=%v", source, ok, err)
		}
		var out assistantwire.InboxChatTitleResult
		if err := json.Unmarshal(raw, &out); err != nil {
			t.Fatal(err)
		}
		return out
	}

	if got := call("larkcli"); got.Title != "Example Room" {
		t.Fatalf("larkcli title = %q, want %q", got.Title, "Example Room")
	}
	if got := call("disabled"); got.Title != "" || disabled.calls != 0 {
		t.Fatalf("disabled title = %q (calls=%d), want empty with 0 calls", got.Title, disabled.calls)
	}
	if got := call("proxied"); got.Title != "" {
		t.Fatalf("proxy title = %q, want empty", got.Title)
	}
	if got := call("failing"); got.Title != "" {
		t.Fatalf("failing title = %q, want empty", got.Title)
	}
	if got := call("missing"); got.Title != "" {
		t.Fatalf("missing title = %q, want empty", got.Title)
	}
}
