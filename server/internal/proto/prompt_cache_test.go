package proto

import (
	"encoding/json"
	"os"
	"path/filepath"
	"reflect"
	"strings"
	"testing"
	"time"

	"github.com/nwverse/persona/server/internal/jsonsubset"
)

// A prompt cache is made only for a reply with a time and a context of at least PromptCacheMinTokens; it expires five
// minutes or an hour after the reply (an hour when the lifetime is unreported or unknown), in whole seconds.
func TestNewPromptCache(t *testing.T) {
	at := time.Date(2026, 11, 29, 9, 0, 0, 700_000_000, time.FixedZone("x", 3600))
	if c := NewPromptCache(at, PromptCacheTTLOneHour, PromptCacheMinTokens-1); c != nil {
		t.Errorf("under the minimum: %+v", c)
	}
	if c := NewPromptCache(time.Time{}, PromptCacheTTLOneHour, 300_000); c != nil {
		t.Errorf("no reply time: %+v", c)
	}
	for _, c := range []struct {
		ttl, want PromptCacheTTL
		expires   string
	}{
		{PromptCacheTTLFiveMinutes, PromptCacheTTLFiveMinutes, "2026-11-29T08:05:00Z"},
		{PromptCacheTTLOneHour, PromptCacheTTLOneHour, "2026-11-29T09:00:00Z"},
		{PromptCacheTTLUnreported, PromptCacheTTLUnreported, "2026-11-29T09:00:00Z"},
		{"", PromptCacheTTLUnreported, "2026-11-29T09:00:00Z"},
		{"one_day", PromptCacheTTLUnreported, "2026-11-29T09:00:00Z"},
	} {
		got := NewPromptCache(at, c.ttl, PromptCacheMinTokens)
		if got == nil || got.Ttl != c.want || got.ExpiresAt.Format(time.RFC3339Nano) != c.expires || got.RewriteTokens != PromptCacheMinTokens {
			t.Errorf("ttl %q: %+v, want %s %s", c.ttl, got, c.want, c.expires)
		}
	}
}

// A session's prompt cache is the top-level "prompt_cache" key, written by appendSession as the reflect encoder writes
// it, read back whole, absent when the row has none, and set copy-on-write so another copy of the row keeps what it
// had; an equal value leaves the row's hierarchy as it is.
func TestSessionPromptCacheWire(t *testing.T) {
	c := NewPromptCache(time.Date(2026, 11, 29, 9, 0, 0, 0, time.UTC), PromptCacheTTLOneHour, 320_000)
	s := Session{MachineID: "studio", SessionID: "s1", State: StateIdle, ContextTokens: 320_000}
	before := s
	s.SetPromptCache(c)
	if before.PromptCache() != nil || s.PromptCache() != c {
		t.Fatal("SetPromptCache changed another copy of the row, or did not set it")
	}
	checkWire(t, "a session with a prompt cache", s)
	s.SetParentAgentID("p1")
	checkWire(t, "a session with a prompt cache and a hierarchy", s)
	b, err := json.Marshal(s)
	if err != nil {
		t.Fatal(err)
	}
	if !strings.Contains(string(b), `"prompt_cache":{"expires_at":"2026-11-29T10:00:00Z","ttl":"one_hour","rewrite_tokens":320000}`) {
		t.Fatalf("encoded %s", b)
	}
	var back Session
	if err := json.Unmarshal(b, &back); err != nil {
		t.Fatal(err)
	}
	if p := back.PromptCache(); p == nil || !p.ExpiresAt.Equal(c.ExpiresAt) || p.Ttl != c.Ttl || p.RewriteTokens != c.RewriteTokens {
		t.Fatalf("read back %+v", p)
	}
	h := back.Hierarchy
	back.SetPromptCache(&PromptCache{ExpiresAt: c.ExpiresAt, Ttl: c.Ttl, RewriteTokens: c.RewriteTokens})
	if back.Hierarchy != h {
		t.Error("an equal prompt cache replaced the row's hierarchy")
	}
	s.SetPromptCache(nil)
	s.SetParentAgentID("")
	if s.Hierarchy != nil {
		t.Fatalf("a row without a prompt cache or anything else kept a hierarchy: %+v", s.Hierarchy)
	}
	if b, _ := json.Marshal(s); strings.Contains(string(b), "prompt_cache") {
		t.Fatalf("a row without a prompt cache wrote one: %s", b)
	}
}

// Every prompt cache spec/fixtures/prompt-cache replays reads into PromptCache and writes back as the same JSON, holds
// to schema/wire/prompt-cache.schema.json, and names a known lifetime.
func TestPromptCacheSamplesRoundTrip(t *testing.T) {
	raw, err := os.ReadFile(filepath.Join("..", "..", "..", "spec", "fixtures", "prompt-cache", "cases.json"))
	if err != nil {
		t.Fatal(err)
	}
	var file struct {
		Cases []struct {
			Name  string `json:"name"`
			Input struct {
				PromptCache json.RawMessage `json:"prompt_cache"`
			} `json:"input"`
		} `json:"cases"`
	}
	if err := json.Unmarshal(raw, &file); err != nil {
		t.Fatal(err)
	}
	data, err := os.ReadFile(filepath.Join("..", "..", "..", "schema", "wire", "prompt-cache.schema.json"))
	if err != nil {
		t.Fatal(err)
	}
	root, err := jsonsubset.Compile(data)
	if err != nil {
		t.Fatal(err)
	}
	schema, _ := root["$defs"].(map[string]any)["PromptCache"].(map[string]any)
	if len(file.Cases) == 0 || schema == nil {
		t.Fatalf("%d cases, schema %v", len(file.Cases), schema)
	}
	for _, c := range file.Cases {
		var pc PromptCache
		if err := json.Unmarshal(c.Input.PromptCache, &pc); err != nil {
			t.Fatalf("%s: %v", c.Name, err)
		}
		if !pc.Ttl.Valid() {
			t.Errorf("%s: lifetime %q", c.Name, pc.Ttl)
		}
		back, err := json.Marshal(pc)
		if err != nil {
			t.Fatal(err)
		}
		var want, got any
		if err := json.Unmarshal(c.Input.PromptCache, &want); err != nil {
			t.Fatal(err)
		}
		if err := json.Unmarshal(back, &got); err != nil {
			t.Fatal(err)
		}
		if !reflect.DeepEqual(got, want) {
			t.Errorf("%s: wrote back %s", c.Name, back)
		}
		decoded, err := jsonsubset.Decode(back)
		if err != nil {
			t.Fatal(err)
		}
		if msg := jsonsubset.ValidateAt(root, schema, decoded, "$", 0); msg != "" {
			t.Errorf("%s: %s", c.Name, msg)
		}
	}
}
