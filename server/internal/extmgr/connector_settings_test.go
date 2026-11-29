package extmgr

import (
	"context"
	"encoding/json"
	"errors"
	"net/http"
	"os"
	"sync"
	"testing"
	"time"

	"github.com/nwverse/persona/server/internal/assistantwire"
	"github.com/nwverse/persona/server/internal/connector"
	"github.com/nwverse/persona/server/internal/db"
	"github.com/nwverse/persona/server/internal/db/dbtest"
)

type settingsTestConnector struct {
	optionsConnector
	id string
}

func (c *settingsTestConnector) ID() string { return c.id }

func (c *settingsTestConnector) PrepareOptions(raw json.RawMessage) (json.RawMessage, func(), error) {
	var options map[string]json.RawMessage
	if err := json.Unmarshal(raw, &options); err != nil {
		return nil, nil, err
	}
	return raw, func() { _ = c.SetOptions(raw) }, nil
}

func settingsTestManager(t *testing.T, store Store) *Manager {
	t.Helper()
	h := newTestManager(t)
	h.store = store
	h.connectors = connector.NewRegistry(nil)
	for _, id := range []string{"github", "example"} {
		if err := h.addConnector(&settingsTestConnector{id: id}); err != nil {
			t.Fatal(err)
		}
	}
	h.restoreConnectorSwitches(t.Context())
	return h
}

func onConnectorSettingsStores(t *testing.T, test func(*testing.T, connectorSettingsStore)) {
	t.Helper()
	t.Run("memory", func(t *testing.T) { test(t, newKeepStore()) })
	t.Run("postgres", func(t *testing.T) {
		url := os.Getenv(dbtest.Env)
		if url == "" {
			t.Skip(dbtest.Env + " not set")
		}
		d, err := db.Open(t.Context(), url, db.ManagerSet)
		if err != nil {
			t.Fatal(err)
		}
		t.Cleanup(d.Close)
		clear := func() {
			var raw json.RawMessage
			if _, err := d.TakeSetting(context.Background(), connectorSettingsKey, &raw); err != nil {
				t.Error(err)
			}
		}
		clear()
		t.Cleanup(clear)
		test(t, d)
	})
}

// Hold a save just before it reaches storage. A read/replace writer would
// already hold an old snapshot when the archive's off switch is committed.
type pausedConnectorSettingsStore struct {
	connectorSettingsStore
	pause func()
}

func (s pausedConnectorSettingsStore) PutSetting(ctx context.Context, key string, v any) error {
	if key == connectorSettingsKey {
		s.pause()
	}
	return s.connectorSettingsStore.PutSetting(ctx, key, v)
}

func (s pausedConnectorSettingsStore) UpdateSetting(ctx context.Context, key string, edit func(json.RawMessage) (json.RawMessage, error)) (json.RawMessage, error) {
	if key == connectorSettingsKey {
		s.pause()
	}
	return s.connectorSettingsStore.UpdateSetting(ctx, key, edit)
}

func TestConnectorArchiveDeleteAndConcurrentSettingsSurviveRestart(t *testing.T) {
	onConnectorSettingsStores(t, func(t *testing.T, store connectorSettingsStore) {
		for _, otherID := range []string{"github", "example"} {
			t.Run(otherID, func(t *testing.T) {
				ctx, cancel := context.WithTimeout(t.Context(), 10*time.Second)
				defer cancel()
				if err := store.PutSetting(ctx, connectorSettingsKey, json.RawMessage(`{
					"archive":{"github":true}, "options":{"github":{"label":"old"}},
					"switch":{"example":true}, "future":{"format":2}
				}`)); err != nil {
					t.Fatal(err)
				}
				saving, releaseSave := make(chan struct{}), make(chan struct{})
				saver := settingsTestManager(t, pausedConnectorSettingsStore{connectorSettingsStore: store, pause: func() {
					close(saving)
					select {
					case <-releaseSave:
					case <-ctx.Done():
					}
				}})
				h := settingsTestManager(t, store)
				a := forgettingAssistant(h)
				cleaning, releaseCleanup := make(chan struct{}), make(chan struct{})
				a.on(assistantwire.MethodKBForget, func(json.RawMessage) (any, error) {
					close(cleaning)
					select {
					case <-releaseCleanup:
						return assistantwire.KBForgotten{Chats: 1}, nil
					case <-ctx.Done():
						return nil, ctx.Err()
					}
				})
				mux := h.routes()
				saved := make(chan error, 1)
				go func() { saved <- saver.setConnectorOptions(ctx, otherID, json.RawMessage(`{"label":"new"}`)) }()
				select {
				case <-saving:
				case err := <-saved:
					t.Fatalf("save ended before reaching storage: %v", err)
				case <-ctx.Done():
					t.Fatal(ctx.Err())
				}
				deleted := make(chan int, 1)
				go func() {
					code, _ := call(t, mux, "DELETE", "/api/v1/connectors/github/archive", h.cfg.Token, "")
					deleted <- code
				}()
				select {
				case <-cleaning:
				case code := <-deleted:
					t.Fatalf("delete returned %d before reaching cleanup", code)
				case <-ctx.Done():
					t.Fatal(ctx.Err())
				}
				if h.connectors.Feeds("github", connector.FeedArchive) {
					t.Fatal("cleanup started before the committed archive switch reached runtime")
				}
				var durable connectorSettings
				if _, err := store.Setting(ctx, connectorSettingsKey, &durable); err != nil || durable.Archive["github"] {
					t.Fatalf("cleanup started before the archive switch was committed: %v, %v", durable.Archive, err)
				}
				if code, out := call(t, mux, "PUT", "/api/v1/connectors/github/settings", h.cfg.Token, `{"archive":true}`); code != http.StatusConflict {
					t.Fatalf("enable during deletion: %d %v", code, out)
				}
				close(releaseSave)
				if err := <-saved; err != nil {
					t.Fatal(err)
				}
				// A different preference on the active manager goes through while cleanup is still running.
				if code, out := call(t, mux, "PUT", "/api/v1/connectors/github/settings", h.cfg.Token, `{"inbox":false}`); code != http.StatusOK {
					t.Fatalf("Inbox save during cleanup: %d %v", code, out)
				}
				close(releaseCleanup)
				if code := <-deleted; code != http.StatusOK {
					t.Fatalf("archive delete: %d", code)
				}

				next := settingsTestManager(t, store)
				if next.connectors.Feeds("github", connector.FeedArchive) || next.connectors.Feeds("github", connector.FeedInbox) ||
					!next.connectors.Enabled("github") || !next.connectors.Enabled("example") {
					t.Fatal("restart lost a feed or connector switch")
				}
				var options map[string]string
				if err := json.Unmarshal(next.optionsOf(otherID), &options); err != nil || options["label"] != "new" {
					t.Fatalf("restart lost the concurrent options save: %v, %v", options, err)
				}
				var all map[string]json.RawMessage
				if _, err := store.Setting(ctx, connectorSettingsKey, &all); err != nil || all["future"] == nil {
					t.Fatalf("an unrelated setting was dropped, %v", err)
				}
			})
		}
	})
}

type rejectingConnectorSettingsStore struct{ Store }

func (rejectingConnectorSettingsStore) UpdateSetting(context.Context, string, func(json.RawMessage) (json.RawMessage, error)) (json.RawMessage, error) {
	return nil, errors.New("settings write rejected")
}

func TestConnectorSettingsCommitFailureKeepsRuntimeAndSkipsCleanup(t *testing.T) {
	h := settingsTestManager(t, rejectingConnectorSettingsStore{newMemStore()})
	a := forgettingAssistant(h)
	mux := h.routes()
	if code, out := call(t, mux, "PUT", "/api/v1/connectors/github/settings", h.cfg.Token, `{"enabled":false,"inbox":false,"options":{"label":"new"}}`); code != http.StatusInternalServerError {
		t.Fatalf("settings with failed commit: %d %v", code, out)
	}
	for _, endpoint := range []string{"archive", "data"} {
		if code, out := call(t, mux, "DELETE", "/api/v1/connectors/github/"+endpoint, h.cfg.Token, ""); code != http.StatusInternalServerError {
			t.Fatalf("%s with failed commit: %d %v", endpoint, code, out)
		}
	}
	if !h.connectors.Enabled("github") || !h.connectors.Feeds("github", connector.FeedArchive) ||
		!h.connectors.Feeds("github", connector.FeedInbox) || string(h.optionsOf("github")) != "{}" {
		t.Fatal("runtime changed without a committed setting")
	}
	if len(a.got(assistantwire.MethodKBForget)) != 0 || len(a.got(assistantwire.MethodInboxForget)) != 0 {
		t.Fatal("cleanup ran without a committed stop")
	}
}

type unreadableConnectorSettingsStore struct {
	*keepStore
	unreadable bool
}

func (s unreadableConnectorSettingsStore) Setting(ctx context.Context, key string, out any) (bool, error) {
	if s.unreadable && key == connectorSettingsKey {
		return false, errors.New("settings unavailable")
	}
	return s.keepStore.Setting(ctx, key, out)
}

func TestConnectorRestartWaitsForReadablePreferences(t *testing.T) {
	store := newKeepStore()
	if err := store.PutSetting(t.Context(), connectorSettingsKey, connectorSettings{Archive: map[string]bool{"github": false}}); err != nil {
		t.Fatal(err)
	}
	h := settingsTestManager(t, unreadableConnectorSettingsStore{keepStore: store, unreadable: true})
	if h.connectors.Enabled("github") || h.connectors.Enabled("example") {
		t.Fatal("unreadable preferences started connectors with defaults")
	}
	h.store = store
	h.retryConnectorPreferences(t.Context())
	if !h.connectors.Enabled("github") || !h.connectors.Enabled("example") || h.connectors.Feeds("github", connector.FeedArchive) {
		t.Fatal("settings recovery failed to restore the saved archive stop")
	}
}

func TestConnectorDataDeleteRetriesRemainingWorkAfterRestart(t *testing.T) {
	store := newKeepStore()
	h := settingsTestManager(t, store)
	a := forgettingAssistant(h)
	var mu sync.Mutex
	archivePresent, inboxPresent := true, true
	a.on(assistantwire.MethodKBForget, func(json.RawMessage) (any, error) {
		mu.Lock()
		defer mu.Unlock()
		if archivePresent {
			archivePresent = false
			return assistantwire.KBForgotten{Chats: 1}, nil
		}
		return assistantwire.KBForgotten{}, nil
	})
	a.on(assistantwire.MethodInboxForget, func(json.RawMessage) (any, error) {
		return nil, errAssistantOffline
	})
	h.inbox.held.Store(&assistantwire.InboxRound{Sources: []assistantwire.InboxSource{{ID: "github"}, {ID: "example"}}})
	path := "/api/v1/connectors/github/data"
	if code, out := call(t, h.routes(), "DELETE", path, h.cfg.Token, ""); code != http.StatusServiceUnavailable {
		t.Fatalf("partial delete: %d %v", code, out)
	}
	if kept := h.inbox.held.Load().Sources; len(kept) != 1 || kept[0].ID != "example" {
		t.Fatalf("a later Inbox round could replay the deleted connector: %v", kept)
	}

	next := settingsTestManager(t, store)
	if next.connectors.Enabled("github") {
		t.Fatal("restart enabled a connector whose cleanup did not finish")
	}
	next.opts.Assistant = h.opts.Assistant
	a.on(assistantwire.MethodInboxForget, func(json.RawMessage) (any, error) {
		mu.Lock()
		defer mu.Unlock()
		if inboxPresent {
			inboxPresent = false
			return assistantwire.InboxForgetResult{Deleted: 1}, nil
		}
		return assistantwire.InboxForgetResult{}, nil
	})
	for _, want := range []float64{1, 0} {
		if code, out := call(t, next.routes(), "DELETE", path, next.cfg.Token, ""); code != http.StatusOK || out["chats"] != 0.0 || out["inbox"] != want {
			t.Fatalf("retry: %d %v, want %g inbox items", code, out, want)
		}
	}
}
