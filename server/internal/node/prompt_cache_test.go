package node

import (
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"github.com/nwverse/persona/server/internal/proto"
)

// A Claude Code session with a context of at least proto.PromptCacheMinTokens carries its prompt cache (#18249): it
// expires the lifetime its latest cache write reports after its latest reply. A tail with no reply keeps both; a tail
// whose replies only read the cache keeps the lifetime; a compaction takes it away; a smaller context has none.
func TestQuickMetaPromptCache(t *testing.T) {
	path := filepath.Join(t.TempDir(), "s.jsonl")
	user := `{"type":"user","cwd":"/tmp/x","timestamp":"2026-01-01T00:00:00.000Z","message":{"role":"user","content":"hi"}}`
	reply := func(id, at, usage string) string {
		return `{"type":"assistant","timestamp":"` + at + `","message":{"model":"claude-opus-5-5","id":"` + id +
			`","role":"assistant","content":[{"type":"text","text":"ok"}],"usage":{"input_tokens":2,"output_tokens":5,` + usage + `}}}`
	}
	add := func(line string) {
		f, err := os.OpenFile(path, os.O_APPEND|os.O_WRONLY|os.O_CREATE, 0o600)
		if err != nil {
			t.Fatal(err)
		}
		_, _ = f.WriteString(line + "\n")
		f.Close()
	}
	cache := func(m quickMeta) *proto.PromptCache {
		var s proto.Session
		setContext(&s, m)
		return s.PromptCache()
	}
	want := func(what string, got *proto.PromptCache, expires string, ttl proto.PromptCacheTTL, tokens int) {
		t.Helper()
		if got == nil || got.ExpiresAt.Format(time.RFC3339) != expires || got.Ttl != ttl || got.RewriteTokens != tokens {
			t.Fatalf("%s: %+v, want %s %s %d", what, got, expires, ttl, tokens)
		}
	}
	add(user)
	add(reply("m1", "2026-01-01T00:00:01.000Z", `"cache_read_input_tokens":0,"cache_creation_input_tokens":90000,"cache_creation":{"ephemeral_5m_input_tokens":0,"ephemeral_1h_input_tokens":90000}`))
	st, _ := os.Stat(path)
	m := readQuickMeta(path, st)
	if c := cache(m); c != nil {
		t.Fatalf("under the minimum: %+v", c)
	}
	add(reply("m2", "2026-01-01T00:10:00.000Z", `"cache_read_input_tokens":90000,"cache_creation_input_tokens":30000,"cache_creation":{"ephemeral_5m_input_tokens":0,"ephemeral_1h_input_tokens":30000}`))
	st, _ = os.Stat(path)
	m = readQuickMetaSince(path, st, m)
	want("an hour's write", cache(m), "2026-01-01T01:10:00Z", proto.PromptCacheTTLOneHour, 120_002)

	add(`{"type":"system","subtype":"x","content":"` + strings.Repeat("a", quickTail+10) + `"}`)
	st, _ = os.Stat(path)
	m = readQuickMetaSince(path, st, m)
	want("a tail with no reply", cache(m), "2026-01-01T01:10:00Z", proto.PromptCacheTTLOneHour, 120_002)

	add(reply("m3", "2026-01-01T00:20:00.000Z", `"cache_read_input_tokens":121000,"cache_creation_input_tokens":0`))
	st, _ = os.Stat(path)
	m = readQuickMetaSince(path, st, m)
	want("a reply that only read the cache", cache(m), "2026-01-01T01:20:00Z", proto.PromptCacheTTLOneHour, 121_002)

	add(reply("m4", "2026-01-01T00:30:00.000Z", `"cache_read_input_tokens":121000,"cache_creation_input_tokens":4000,"cache_creation":{"ephemeral_5m_input_tokens":4000,"ephemeral_1h_input_tokens":0}`))
	st, _ = os.Stat(path)
	m = readQuickMetaSince(path, st, m)
	want("a five-minute write", cache(m), "2026-01-01T00:35:00Z", proto.PromptCacheTTLFiveMinutes, 125_002)

	add(`{"type":"system","subtype":"compact_boundary","timestamp":"2026-01-01T00:40:00.000Z","compactMetadata":{"trigger":"manual","preTokens":125002,"postTokens":9000}}`)
	st, _ = os.Stat(path)
	m = readQuickMetaSince(path, st, m)
	if c := cache(m); c != nil {
		t.Fatalf("after a compaction: %+v", c)
	}

	// A row that had one loses it when the context is no longer known.
	var s proto.Session
	s.SetPromptCache(proto.NewPromptCache(time.Now(), proto.PromptCacheTTLOneHour, 200_000))
	if setContext(&s, m); s.PromptCache() != nil {
		t.Fatalf("kept %+v", s.PromptCache())
	}
}

// A Codex rollout reports no cache lifetime: its session carries no prompt cache, however large its context.
func TestQuickMetaPromptCacheCodex(t *testing.T) {
	path := filepath.Join(t.TempDir(), "rollout.jsonl")
	body := `{"timestamp":"2026-01-01T00:00:00.000Z","type":"session_meta","payload":{"id":"t1","cwd":"/tmp/x"}}` + "\n" +
		`{"timestamp":"2026-01-01T00:00:09.000Z","type":"event_msg","payload":{"type":"token_count","info":{"total_token_usage":{"input_tokens":400000,"output_tokens":10},"last_token_usage":{"input_tokens":300000,"output_tokens":4},"model_context_window":475000}}}` + "\n"
	if err := os.WriteFile(path, []byte(body), 0o600); err != nil {
		t.Fatal(err)
	}
	st, _ := os.Stat(path)
	m := readQuickMeta(path, st)
	var s proto.Session
	if setContext(&s, m); m.contextTokens != 300_000 || s.PromptCache() != nil {
		t.Fatalf("codex: context %d, prompt cache %+v", m.contextTokens, s.PromptCache())
	}
}
