package node

import (
	"context"
	"errors"
	"fmt"
	"maps"
	"os"
	"path/filepath"
	"slices"
	"strings"
	"testing"
	"time"

	"github.com/nwverse/persona/server/internal/proto"
)

func TestParseClaudeStatusAccount(t *testing.T) {
	for name, tc := range map[string]struct {
		in   string
		want *proto.UsageAccountDetails
	}{
		"both":          {`{"persona_account":{"email":" me@example.com ","plan":"max"}}`, &proto.UsageAccountDetails{Email: "me@example.com", Plan: "max"}},
		"plan only":     {`{"persona_account":{"plan":"pro"}}`, &proto.UsageAccountDetails{Plan: "pro"}},
		"none":          {`{"rate_limits":{}}`, nil},
		"empty":         {`{"persona_account":{"email":" ","plan":""}}`, nil},
		"not json":      {`statusline`, nil},
		"wrong type":    {`{"persona_account":"me@example.com"}`, nil},
		"long email":    {fmt.Sprintf(`{"persona_account":{"email":%q,"plan":"max"}}`, strings.Repeat("a", 250)+"@x.io"), &proto.UsageAccountDetails{Plan: "max"}},
		"long plan":     {fmt.Sprintf(`{"persona_account":{"email":"me@example.com","plan":%q}}`, strings.Repeat("p", 65)), &proto.UsageAccountDetails{Email: "me@example.com"}},
		"both too long": {fmt.Sprintf(`{"persona_account":{"email":%q,"plan":%q}}`, strings.Repeat("a", 255), strings.Repeat("p", 65)), nil},
	} {
		got := parseClaudeStatusAccount([]byte(tc.in))
		if (got == nil) != (tc.want == nil) || (got != nil && *got != *tc.want) {
			t.Errorf("%s: got %+v, want %+v", name, got, tc.want)
		}
	}
}

// usage.windows.refresh runs a polling round before it answers; usage.windows answers what the last round kept.
func TestUsageWindowsRefreshAnswersANewRound(t *testing.T) {
	useFakeClaudeUsageCLI(t)
	prevCodex := codexUsageCLI
	codexUsageCLI = func() (string, error) { return "", os.ErrNotExist }
	t.Cleanup(func() { codexUsageCLI = prevCodex })

	home := t.TempDir()
	defaultDir := filepath.Join(home, ".claude")
	if err := os.MkdirAll(defaultDir, 0o700); err != nil {
		t.Fatal(err)
	}
	t.Setenv("HOME", home)
	t.Setenv("CLAUDE_CONFIG_DIR", "")
	t.Setenv("PERSONA_TEST_CLAUDE_DEFAULT_DIR", defaultDir)

	nodeDir := t.TempDir()
	if err := os.MkdirAll(filepath.Join(nodeDir, "usage"), 0o700); err != nil {
		t.Fatal(err)
	}
	now := time.Now().UTC().Truncate(time.Second)
	drop := func(used int) {
		t.Helper()
		data := fmt.Sprintf(`{"rate_limits":{"five_hour":{"used_percentage":%d,"resets_at":%d}},"persona_account":{"email":"me@example.com","plan":"max"}}`, used, now.Add(2*time.Hour).Unix())
		if err := os.WriteFile(filepath.Join(nodeDir, "usage", "claude-work.json"), []byte(data), 0o600); err != nil {
			t.Fatal(err)
		}
	}
	drop(25)

	n := &Node{home: home, dir: nodeDir, cdirs: newClaudeDirs()}
	n.cdirs.scan = func() map[int]procEnv { return nil }
	used := func(snap proto.UsageSnapshot) float64 {
		t.Helper()
		if len(snap.Accounts) != 1 || len(snap.Accounts[0].Windows) != 1 {
			t.Fatalf("snapshot: %+v", snap)
		}
		if d := snap.Accounts[0].Details; d == nil || d.Email != "me@example.com" || d.Plan != "max" {
			t.Fatalf("details: %+v", snap.Accounts[0])
		}
		return snap.Accounts[0].Windows[0].UsedPercent
	}
	if got := used(n.usageSnapshot()); got != 25 {
		t.Fatalf("first answer: %v", got)
	}
	drop(70)
	if got := used(n.usageSnapshot()); got != 25 {
		t.Fatalf("usage.windows answers the kept snapshot: %v", got)
	}
	snap, err := n.usageWindowsRefresh(t.Context(), struct{}{})
	if err != nil || used(snap) != 70 {
		t.Fatalf("refresh: %+v %v", snap, err)
	}

	ctx, cancel := context.WithCancel(t.Context())
	cancel()
	if _, err := n.usageWindowsRefresh(ctx, struct{}{}); !errors.Is(err, context.Canceled) {
		t.Fatalf("a dropped round is an error: %v", err)
	}

	n.setUsageWindows(false)
	if snap, err := n.usageWindowsRefresh(t.Context(), struct{}{}); err != nil || snap.Enabled || len(snap.Accounts) != 0 {
		t.Fatalf("off: %+v %v", snap, err)
	}
}

// A newer CLI reading of the same account (resets a few seconds apart) takes an older named drop's place and its name,
// so the account keeps one row on the manager, which matches reset seconds exactly; when a fresh drop or one at least
// as new replaces the reading, the named drop keeps its place and its name. A reading that matches the drops
// of two named accounts cannot say which one it is: both drops stay, and so does the reading.
func TestDedupeClaudeUsageKeepsNamedDrops(t *testing.T) {
	now := time.Date(2026, 11, 21, 12, 0, 0, 0, time.UTC)
	r1 := now.Add(3 * time.Hour)
	named := func(email string) proto.UsageNodeAccount {
		return proto.UsageNodeAccount{
			UsageAccount: proto.UsageAccount{Provider: "claude", Name: "Claude", SampledAt: now.Add(-time.Hour),
				Windows: []proto.UsageWindow{{Label: "5h", WindowMinutes: 300, UsedPercent: 31, ResetsAt: &r1}}},
			Details: &proto.UsageAccountDetails{Email: email},
		}
	}
	accounts := map[string]proto.UsageNodeAccount{
		"claude:claude-a.json": named("a@example.com"),
		"claude:claude-b.json": named("b@example.com"),
		claudeUsagePrefix + "x": {UsageAccount: proto.UsageAccount{Provider: "claude", Name: "Claude Pro", SampledAt: now,
			Windows: []proto.UsageWindow{{Label: "5h", WindowMinutes: 300, UsedPercent: 40, ResetsAt: &r1}}}},
	}
	dedupeClaudeUsage(accounts, now)
	if len(accounts) != 3 {
		t.Fatalf("want both named drops and the CLI reading, got %v", slices.Collect(maps.Keys(accounts)))
	}
	if d := accounts[claudeUsagePrefix+"x"].Details; d != nil {
		t.Fatalf("an ambiguous reading took a name: %+v", d)
	}

	jitter := r1.Add(3 * time.Second)
	cli := func(sampled time.Time) proto.UsageNodeAccount {
		return proto.UsageNodeAccount{UsageAccount: proto.UsageAccount{Provider: "claude", Name: "Claude Pro", SampledAt: sampled,
			Windows: []proto.UsageWindow{{Label: "5h", WindowMinutes: 300, UsedPercent: 40, ResetsAt: &jitter}}}}
	}
	one := map[string]proto.UsageNodeAccount{"claude:claude-a.json": named("a@example.com"), claudeUsagePrefix + "x": cli(now)}
	dedupeClaudeUsage(one, now)
	got, ok := one[claudeUsagePrefix+"x"]
	if len(one) != 1 || !ok || got.Details == nil || got.Details.Email != "a@example.com" || got.Windows[0].UsedPercent != 40 {
		t.Fatalf("the newer reading should replace the named drop and carry its name: %+v", one)
	}

	// A still newer stream reading of the account takes over from the CLI reading and keeps the name.
	streamed := map[string]proto.UsageNodeAccount{"claude:claude-a.json": named("a@example.com"), claudeUsagePrefix + "x": cli(now.Add(-time.Minute)),
		"claude-stream:s": {UsageAccount: proto.UsageAccount{Provider: "claude", Name: "Claude", SampledAt: now,
			Windows: []proto.UsageWindow{{Label: "5h", WindowMinutes: 300, UsedPercent: 45, ResetsAt: &jitter}}}}}
	dedupeClaudeUsage(streamed, now)
	if s, ok := streamed["claude-stream:s"]; len(streamed) != 1 || !ok || s.Details == nil || s.Details.Email != "a@example.com" || s.Windows[0].UsedPercent != 45 {
		t.Fatalf("the stream reading should carry the name on: %+v", streamed)
	}

	// Two drops name the same account: the reading carries the details of the last one by file name.
	twice := map[string]proto.UsageNodeAccount{"claude:claude-a.json": named("a@example.com"), "claude:claude-b.json": named("A@example.com"),
		claudeUsagePrefix + "x": cli(now)}
	twice["claude:claude-a.json"].Details.Plan, twice["claude:claude-b.json"].Details.Plan = "pro", "max"
	dedupeClaudeUsage(twice, now)
	if got := twice[claudeUsagePrefix+"x"]; len(twice) != 1 || got.Details == nil || got.Details.Plan != "max" {
		t.Fatalf("the reading should replace both drops and carry the last one's details: %+v", twice)
	}

	older := map[string]proto.UsageNodeAccount{"claude:claude-a.json": named("a@example.com"), claudeUsagePrefix + "x": cli(now.Add(-2 * time.Hour))}
	dedupeClaudeUsage(older, now)
	if _, ok := older["claude:claude-a.json"]; len(older) != 1 || !ok {
		t.Fatalf("an older reading yields to the named drop: %v", slices.Collect(maps.Keys(older)))
	}

	// A drop at least as new as the reading, stale or fresh, replaces it: the named drop it would have replaced keeps its
	// place and its name, whichever of the drops' file names sorts first, and the newer drop stays as it is.
	drop := func(sampled time.Time, details *proto.UsageAccountDetails, wins ...proto.UsageWindow) proto.UsageNodeAccount {
		return proto.UsageNodeAccount{UsageAccount: proto.UsageAccount{Provider: "claude", Name: "Claude", SampledAt: sampled,
			Windows: wins}, Details: details}
	}
	five := proto.UsageWindow{Label: "5h", WindowMinutes: 300, UsedPercent: 50, ResetsAt: &r1}
	for _, sampled := range []time.Time{now.Add(-20 * time.Minute), now.Add(-30 * time.Minute), now.Add(-time.Minute)} {
		for _, details := range []*proto.UsageAccountDetails{nil, {Plan: "max"}} {
			for _, files := range [][2]string{{"claude:claude-a.json", "claude:claude-b.json"}, {"claude:claude-b.json", "claude:claude-a.json"}} {
				newer := map[string]proto.UsageNodeAccount{files[0]: named("a@example.com"), files[1]: drop(sampled, details, five),
					claudeUsagePrefix + "x": cli(now.Add(-30 * time.Minute))}
				dedupeClaudeUsage(newer, now)
				n, nok := newer[files[0]]
				d, dok := newer[files[1]]
				_, cok := newer[claudeUsagePrefix+"x"]
				if !nok || !dok || cok || n.Details == nil || n.Details.Email != "a@example.com" || n.Windows[0].UsedPercent != 31 ||
					d.Details != details || d.Windows[0].UsedPercent != 50 {
					t.Fatalf("a newer drop (sampled %v ago, details %+v, named drop %s) should replace the reading, not the named drop: %+v",
						now.Sub(sampled), details, files[0], newer)
				}
			}
		}
	}

	// The reading matches the named drop on its 5h window and a fresh drop on its 7d window, which the named drop does
	// not have: the fresh drop replaces the reading, and the name stays on its own drop.
	r7 := now.Add(6 * 24 * time.Hour)
	week := proto.UsageWindow{Label: "7d", WindowMinutes: 10080, UsedPercent: 20, ResetsAt: &r7}
	bridged := map[string]proto.UsageNodeAccount{"claude:claude-a.json": drop(now.Add(-time.Hour), &proto.UsageAccountDetails{Email: "a@example.com"}, five),
		"claude:claude-b.json": drop(now.Add(-time.Minute), nil, week), claudeUsagePrefix + "x": drop(now.Add(-30*time.Minute), nil, five, week)}
	dedupeClaudeUsage(bridged, now)
	a, aok := bridged["claude:claude-a.json"]
	b, bok := bridged["claude:claude-b.json"]
	if _, cok := bridged[claudeUsagePrefix+"x"]; !aok || !bok || cok || a.Details == nil || a.Details.Email != "a@example.com" || b.Details != nil {
		t.Fatalf("the name should stay on its own drop: %+v", bridged)
	}
}
