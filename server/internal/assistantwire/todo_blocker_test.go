package assistantwire

import (
	"encoding/json"
	"fmt"
	"testing"
)

func TestTodoActiveBlockerWireEnums(t *testing.T) {
	for _, tc := range []struct {
		kind, state           string
		validKind, validState bool
	}{
		{kind: "todo_done", state: "active", validKind: true, validState: true},
		{kind: "todo_stage", state: "resolved", validKind: true, validState: true},
		{kind: "external_pr", state: "cancelled", validKind: true, validState: true},
		{kind: "write_conflict", state: "active", validKind: true, validState: true},
		{kind: "merge_train", state: "active", validKind: true, validState: true},
		{kind: "owner_decision", state: "future_state", validKind: true},
		{kind: "future_kind", state: "active", validState: true},
		{},
	} {
		t.Run(tc.kind+"/"+tc.state, func(t *testing.T) {
			raw := fmt.Sprintf(`{"id":"blk_example","kind":%q,"target_ref":"todo_example","state":%q}`, tc.kind, tc.state)
			var blocker TodoActiveBlocker
			if err := json.Unmarshal([]byte(raw), &blocker); err != nil {
				t.Fatal(err)
			}
			if blocker.Kind.Valid() != tc.validKind || blocker.State.Valid() != tc.validState {
				t.Fatalf("kind %q valid=%t, state %q valid=%t", blocker.Kind, blocker.Kind.Valid(), blocker.State, blocker.State.Valid())
			}
			got, err := json.Marshal(blocker)
			if err != nil {
				t.Fatal(err)
			}
			if string(got) != raw {
				t.Fatalf("round-trip = %s, want %s", got, raw)
			}
		})
	}
}

func TestTodoSharedBlockerWireEnum(t *testing.T) {
	for _, tc := range []struct {
		kind  string
		valid bool
	}{
		{kind: "pull_request", valid: true},
		{kind: "issue", valid: true},
		{kind: "external_target", valid: true},
		{kind: "todo", valid: true},
		{kind: "future_kind"},
		{},
	} {
		t.Run(tc.kind, func(t *testing.T) {
			raw := fmt.Sprintf(`{"key":"group","kind":%q,"label":"Release checklist","todo_ids":["todo_a","todo_b"],"count":2}`, tc.kind)
			var blocker TodoSharedBlocker
			if err := json.Unmarshal([]byte(raw), &blocker); err != nil {
				t.Fatal(err)
			}
			if blocker.Kind.Valid() != tc.valid {
				t.Fatalf("kind %q valid=%t, want %t", blocker.Kind, blocker.Kind.Valid(), tc.valid)
			}
			got, err := json.Marshal(blocker)
			if err != nil {
				t.Fatal(err)
			}
			if string(got) != raw {
				t.Fatalf("round-trip = %s, want %s", got, raw)
			}
		})
	}
}
