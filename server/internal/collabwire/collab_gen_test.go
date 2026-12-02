package collabwire

import (
	"encoding/json"
	"os"
	"path/filepath"
	"reflect"
	"testing"
)

func TestCollabWireFixturesRoundTrip(t *testing.T) {
	raw, err := os.ReadFile(filepath.Join("..", "..", "..", "spec", "fixtures", "collab", "cases.json"))
	if err != nil {
		t.Fatalf("read fixtures: %v", err)
	}
	var doc struct {
		Cases []struct {
			Name     string `json:"name"`
			Expected struct {
				Definition string          `json:"definition"`
				Value      json.RawMessage `json:"value"`
			} `json:"expected"`
		} `json:"cases"`
	}
	if err := json.Unmarshal(raw, &doc); err != nil {
		t.Fatalf("decode fixtures: %v", err)
	}
	if len(doc.Cases) == 0 {
		t.Fatal("expected non-empty collab fixtures")
	}
	for _, tc := range doc.Cases {
		makeTarget, ok := collabDefs[tc.Expected.Definition]
		if !ok {
			t.Fatalf("case %s: unknown definition %q", tc.Name, tc.Expected.Definition)
		}
		dst := makeTarget()
		if err := json.Unmarshal(tc.Expected.Value, dst); err != nil {
			t.Fatalf("case %s (%s): unmarshal failed: %v", tc.Name, tc.Expected.Definition, err)
		}
		reencoded, err := json.Marshal(dst)
		if err != nil {
			t.Fatalf("case %s (%s): marshal failed: %v", tc.Name, tc.Expected.Definition, err)
		}
		var wantVal, gotVal any
		if err := json.Unmarshal(tc.Expected.Value, &wantVal); err != nil {
			t.Fatalf("case %s: decode want: %v", tc.Name, err)
		}
		if err := json.Unmarshal(reencoded, &gotVal); err != nil {
			t.Fatalf("case %s: decode got: %v", tc.Name, err)
		}
		if !reflect.DeepEqual(wantVal, gotVal) {
			t.Fatalf("case %s (%s): round-trip mismatch\nwant: %s\ngot:  %s", tc.Name, tc.Expected.Definition, tc.Expected.Value, reencoded)
		}
	}
}

func TestUnknownClosedEnumReportsHook(t *testing.T) {
	var seenEnum, seenRaw string
	prev := CollabWireUnknownEnum
	CollabWireUnknownEnum = func(enum, raw string) {
		seenEnum, seenRaw = enum, raw
	}
	defer func() { CollabWireUnknownEnum = prev }()

	var mode RunPolicyMode
	if err := json.Unmarshal([]byte(`"future_swarm_mode"`), &mode); err != nil {
		t.Fatalf("unmarshal future enum: %v", err)
	}
	if mode.Valid() {
		t.Fatalf("expected unknown RunPolicyMode to report Valid() == false")
	}
	if seenEnum != "RunPolicyMode" || seenRaw != "future_swarm_mode" {
		t.Fatalf("unexpected unknown enum hook values: (%q, %q)", seenEnum, seenRaw)
	}
}
