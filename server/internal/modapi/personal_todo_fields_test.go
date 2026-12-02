package modapi

import (
	"encoding/json"
	"testing"
)

func TestPersonalTodoDateInputKeepsOmissionAndNullDistinct(t *testing.T) {
	for _, raw := range []string{`{}`, `{"due_at":null}`, `{"due_at":""}`, `{"due_at":"2026-12-03T09:30:00+08:00"}`} {
		var in struct {
			DueAt TodoDateInput `json:"due_at,omitzero"`
		}
		if err := json.Unmarshal([]byte(raw), &in); err != nil {
			t.Fatal(err)
		}
		got, err := json.Marshal(in)
		if err != nil || string(got) != raw {
			t.Errorf("date field round trip: got %s (%v), want %s", got, err, raw)
		}
	}
}

func TestPersonalTodoTimeKeepsAnExplicitZeroInstant(t *testing.T) {
	for _, raw := range []string{`{}`, `{"due_at":"0001-01-01T00:00:00Z"}`, `{"due_at":"2026-12-03T01:30:00.123456Z"}`} {
		var in struct {
			DueAt PersonalTodoTime `json:"due_at,omitzero"`
		}
		if err := json.Unmarshal([]byte(raw), &in); err != nil {
			t.Fatal(err)
		}
		got, err := json.Marshal(in)
		if err != nil || string(got) != raw {
			t.Errorf("time field round trip: got %s (%v), want %s", got, err, raw)
		}
	}
}
