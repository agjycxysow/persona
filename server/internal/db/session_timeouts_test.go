package db

import (
	"context"
	"errors"
	"os"
	"testing"
	"time"

	"github.com/jackc/pgx/v5/pgconn"
)

// TestPoolSessionTimeoutsRoleDefaultsAndKillSwitch verifies per-role Postgres timeouts for
// :fg, :bg, and :ctl pools and confirms PERSONA_DB_SESSION_TIMEOUTS=off disables them instantly.
func TestPoolSessionTimeoutsRoleDefaultsAndKillSwitch(t *testing.T) {
	url := os.Getenv("PERSONA_TEST_DATABASE_URL")
	if url == "" {
		t.Skip("PERSONA_TEST_DATABASE_URL not set")
	}
	_ = open(t)
	ctx := t.Context()

	d, err := Open(ctx, url, ManagerSet,
		WithPoolRole(PoolForeground), WithMaxConns(2),
		WithRolePool(PoolBackground, 2),
		WithRolePool(PoolControl, 1),
	)
	if err != nil {
		t.Fatal(err)
	}
	defer d.Close()

	check := func(roleCtx context.Context, wantIdle, wantLock string) {
		t.Helper()
		var gotIdle, gotLock string
		if err := d.QueryRow(roleCtx, `SELECT current_setting('idle_in_transaction_session_timeout'), current_setting('lock_timeout')`).Scan(&gotIdle, &gotLock); err != nil {
			t.Fatalf("read PG timeouts: %v", err)
		}
		if gotIdle != wantIdle || gotLock != wantLock {
			t.Fatalf("PG timeouts = (idle=%q, lock=%q), want (%q, %q)", gotIdle, gotLock, wantIdle, wantLock)
		}
	}
	check(ctx, "30s", "15s")
	check(Background(ctx), "1min", "30s")
	check(Control(ctx), "10s", "5s")

	// Kill switch disables all session timeouts on newly opened pools.
	t.Setenv(EnvSessionTimeouts, "off")
	offDB, err := Open(ctx, url, ManagerSet, WithPoolRole(PoolForeground), WithMaxConns(1))
	if err != nil {
		t.Fatal(err)
	}
	defer offDB.Close()
	var gotIdle, gotLock string
	if err := offDB.QueryRow(ctx, `SELECT current_setting('idle_in_transaction_session_timeout'), current_setting('lock_timeout')`).Scan(&gotIdle, &gotLock); err != nil {
		t.Fatal(err)
	}
	if gotIdle != "0" || gotLock != "0" {
		t.Fatalf("with %s=off, got (idle=%q, lock=%q), want (0, 0)", EnvSessionTimeouts, gotIdle, gotLock)
	}
}

// TestPoolSessionTimeoutsTerminateLeakedTxAndRecover proves that a deliberately leaked open
// transaction is terminated by PostgreSQL with SQLSTATE 25P03 (idle_in_transaction_session_timeout)
// and that a MaxConns=1 pool recovers automatically for subsequent healthy queries (#18578 PR-3).
func TestPoolSessionTimeoutsTerminateLeakedTxAndRecover(t *testing.T) {
	url := os.Getenv("PERSONA_TEST_DATABASE_URL")
	if url == "" {
		t.Skip("PERSONA_TEST_DATABASE_URL not set")
	}
	_ = open(t)
	ctx := t.Context()

	d, err := Open(ctx, url, ManagerSet,
		WithPoolRole(PoolForeground),
		WithMaxConns(1),
		WithSessionTimeouts(250*time.Millisecond, 500*time.Millisecond),
		WithDefaultAcquireWait(3*time.Second),
	)
	if err != nil {
		t.Fatal(err)
	}
	defer d.Close()

	// Intentionally open a transaction and hold it idle past idle_in_transaction_session_timeout.
	tx, err := d.pool.Begin(ctx)
	if err != nil {
		t.Fatalf("Begin: %v", err)
	}
	var one int
	if err := tx.QueryRow(ctx, `SELECT 1`).Scan(&one); err != nil || one != 1 {
		_ = tx.Rollback(ctx)
		t.Fatalf("initial SELECT 1 in tx: one=%d err=%v", one, err)
	}
	time.Sleep(550 * time.Millisecond) // sleep-ok: wait past PG 250ms idle_in_transaction_session_timeout

	err = tx.QueryRow(ctx, `SELECT 1`).Scan(&one)
	_ = tx.Rollback(ctx)
	if err == nil {
		t.Fatal("expected leaked transaction to be terminated by idle_in_transaction_session_timeout")
	}
	var pgErr *pgconn.PgError
	if errors.As(err, &pgErr) {
		if pgErr.Code != "25P03" {
			t.Fatalf("got PG SQLSTATE %q (%v), want 25P03 (idle_in_transaction_session_timeout)", pgErr.Code, err)
		}
	}
	// Note: PG 18 sends FATAL 25P03 and closes the backend; pgx surfaces either PgError(25P03) or
	// connection closed depending on write/read timing, both of which terminate the leaked tx.

	// The MaxConns=1 pool must automatically replace the dead connection and serve healthy queries.
	var recovered int
	if err := d.QueryRow(ctx, `SELECT 42`).Scan(&recovered); err != nil || recovered != 42 {
		t.Fatalf("pool did not recover after 25P03 termination: got=%d err=%v", recovered, err)
	}
}
