package db

import (
	"context"
	"encoding/json"
	"errors"
	"testing"
	"time"
)

func TestUpdateSettingSerializesIndependentPools(t *testing.T) {
	db := open(t)
	other := connectTestDB(t)
	ctx, cancel := context.WithTimeout(t.Context(), 10*time.Second)
	defer cancel()

	const key = "connector-preferences-test"
	patch := func(field string, value bool) func(json.RawMessage) (json.RawMessage, error) {
		return func(raw json.RawMessage) (json.RawMessage, error) {
			current := map[string]bool{}
			if raw != nil {
				if err := json.Unmarshal(raw, &current); err != nil {
					return nil, err
				}
			}
			current[field] = value
			return json.Marshal(current)
		}
	}

	firstEntered, releaseFirst := make(chan struct{}), make(chan struct{})
	first, second := make(chan error, 1), make(chan error, 1)
	go func() {
		_, err := db.UpdateSetting(ctx, key, func(raw json.RawMessage) (json.RawMessage, error) {
			close(firstEntered)
			select {
			case <-releaseFirst:
				return patch("archive", false)(raw)
			case <-ctx.Done():
				return nil, ctx.Err()
			}
		})
		first <- err
	}()
	select {
	case <-firstEntered:
	case err := <-first:
		t.Fatalf("first update did not enter the edit: %v", err)
	case <-ctx.Done():
		t.Fatal(ctx.Err())
	}
	go func() {
		raw, err := other.UpdateSetting(ctx, key, patch("inbox", true))
		if err == nil {
			var committed map[string]bool
			if err = json.Unmarshal(raw, &committed); err == nil {
				if archive, ok := committed["archive"]; !ok || archive || !committed["inbox"] {
					err = errors.New("second update did not return both committed fields")
				}
			}
		}
		second <- err
	}()
	check := time.NewTicker(5 * time.Millisecond)
	defer check.Stop()
	for {
		var blocked bool
		err := db.pool.QueryRow(ctx, `SELECT EXISTS (
			SELECT 1 FROM pg_stat_activity WHERE datname = current_database()
				AND cardinality(pg_blocking_pids(pid)) > 0
		)`).Scan(&blocked)
		if err != nil {
			t.Fatal(err)
		}
		if blocked {
			break
		}
		select {
		case err := <-second:
			t.Fatalf("a second writer finished before the first released its transaction: %v", err)
		case <-check.C:
		case <-ctx.Done():
			t.Fatal(ctx.Err())
		}
	}
	close(releaseFirst)
	if err := <-first; err != nil {
		t.Fatal(err)
	}
	if err := <-second; err != nil {
		t.Fatal(err)
	}

	refused := errors.New("edit refused")
	if raw, err := db.UpdateSetting(ctx, key, func(json.RawMessage) (json.RawMessage, error) {
		return json.RawMessage(`{}`), refused
	}); raw != nil || !errors.Is(err, refused) {
		t.Fatalf("refused edit returned %s, %v", raw, err)
	}
	var saved map[string]bool
	if ok, err := other.Setting(ctx, key, &saved); err != nil || !ok || len(saved) != 2 || saved["archive"] || !saved["inbox"] {
		t.Fatalf("saved settings = %v, %v, %v", saved, ok, err)
	}
}
