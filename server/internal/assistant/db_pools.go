package assistant

import (
	"context"
	"time"

	"github.com/nwverse/persona/server/internal/db"
)

// The manager's connection bulkheads (#18578): requests, its own loops and the control plane each get a pool of
// their own, so a loop or a stuck transaction that exhausts one cannot starve the others. One manager holds 20
// connections; two overlapping a rolling restart hold 40, next to the hub's 8, under Postgres' default 100.
const (
	foregroundConns = 12 // RPC handlers, tools, interactions, logical calls, state loads
	backgroundConns = 6  // loops, sweeps, recovery, metrics and usage batches, node states, the search index
	controlConns    = 2  // probes, pg_stat_activity, readiness refreshes
)

// managerPools are the db.Open options of the manager's database.
func managerPools(logf func(string, ...any)) []db.OpenOption {
	return []db.OpenOption{
		db.WithPoolRole(db.PoolForeground), db.WithMaxConns(foregroundConns),
		db.WithRolePool(db.PoolBackground, backgroundConns), db.WithRolePool(db.PoolControl, controlConns),
		db.WithLogf(logf),
	}
}

// checkPoolCapacity warns at start when the server's max_connections leaves no room for this manager's pools and a
// second one overlapping a restart. Best effort: a role that may not read the setting gets a line, never a failure.
func checkPoolCapacity(ctx context.Context, d *db.DB, logf func(string, ...any)) {
	ctx, cancel := context.WithTimeout(ctx, 3*time.Second)
	defer cancel()
	c, err := d.CheckPoolCapacity(ctx)
	if err != nil {
		logf("database: could not check max_connections for the %d connections of the pools (continuing): %v", foregroundConns+backgroundConns+controlConns, err)
		return
	}
	if room := c.Headroom(); room < c.Wanted {
		logf("database: max_connections=%d (reserved %d, %d open elsewhere) leaves room for %d more beyond this manager's %d pooled connections: "+
			"a second manager overlapping a restart (another %d) may be refused; raise max_connections", c.MaxConnections, c.Reserved,
			c.InUse-c.Ours, room, c.Wanted, c.Wanted)
	}
}
