package db

import "context"

// LimitPoolForTest reopens d's guarded pool(s) on the same database with at most maxConns connections each, so a test
// can prove a path never needs a second connection while it holds one (#18578: with MaxConns=1, holding a transaction
// across a node call that re-enters the store deadlocks at once instead of only under load). Production code never
// calls it.
func (d *DB) LimitPoolForTest(ctx context.Context, maxConns int32) error {
	if maxConns <= 0 {
		maxConns = 1
	}
	old := d.pool
	cfg := &openConfig{
		maxConns:    maxConns,
		role:        old.primary.role,
		acquireWait: old.guard.acquireWait,
		reportAfter: old.guard.reportAfter,
		strict:      old.guard.strict,
		guardOff:    old.guard.off,
		logf:        old.guard.logf,
		pids:        d.pids,
	}
	for _, rp := range old.all[1:] {
		cfg.extra = append(cfg.extra, rolePoolSpec{role: rp.role, maxConns: maxConns})
	}
	pool, err := openPools(ctx, old.primary.p.Config().ConnString(), appName(d.sets), cfg)
	if err != nil {
		return err
	}
	d.pool = pool
	old.Close()
	return nil
}
