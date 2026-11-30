package db

import (
	"context"
	"testing"
	"time"

	"github.com/nwverse/persona/server/internal/proto"
)

// TestNorthStarCardsReadsStatusAndResolution proves the readout's card query also returns status and resolved_at
// (columns present since the initial schema), which the pending-authorization caliber needs.
func TestNorthStarCardsReadsStatusAndResolution(t *testing.T) {
	d := open(t)
	ctx := context.Background()
	created := time.Date(2026, 11, 11, 9, 0, 0, 0, time.UTC)
	notified := created.Add(time.Hour)
	resolved := created.Add(3 * time.Hour)
	for _, ix := range []proto.Interaction{
		{ID: "ns-pending", MachineID: "m", SessionID: "s", Kind: proto.IxPermission, CreatedAt: created},
		{ID: "ns-resolved", MachineID: "m", SessionID: "s", Kind: proto.IxPermission, CreatedAt: created},
	} {
		if err := d.InsertInteraction(ctx, ix); err != nil {
			t.Fatal(err)
		}
	}
	exec := func(query string, args ...any) {
		t.Helper()
		if _, err := d.pool.Exec(ctx, query, args...); err != nil {
			t.Fatal(err)
		}
	}
	exec(`UPDATE interactions SET user_notified_at = $2, status = 'pending', resolved_at = NULL WHERE id = $1`, "ns-pending", notified)
	exec(`UPDATE interactions SET user_notified_at = $2, status = 'resolved', resolved_at = $3 WHERE id = $1`, "ns-resolved", notified, resolved)

	cards, err := d.NorthStarCards(ctx, created.Add(-time.Hour), created.Add(24*time.Hour))
	if err != nil {
		t.Fatal(err)
	}
	byID := map[string]NorthStarCard{}
	for _, c := range cards {
		byID[c.ID] = c
	}
	pending, ok := byID["ns-pending"]
	if !ok {
		t.Fatalf("pending card not read: %+v", cards)
	}
	if pending.Status != "pending" || pending.ResolvedAt != nil {
		t.Fatalf("pending card status=%q resolved_at=%v, want pending/nil", pending.Status, pending.ResolvedAt)
	}
	done, ok := byID["ns-resolved"]
	if !ok {
		t.Fatalf("resolved card not read: %+v", cards)
	}
	if done.Status != "resolved" || done.ResolvedAt == nil || !done.ResolvedAt.Equal(resolved) {
		t.Fatalf("resolved card status=%q resolved_at=%v, want resolved/%v", done.Status, done.ResolvedAt, resolved)
	}
}
