package weeklyreview

import (
	"bytes"
	"encoding/json"
	"errors"
	"fmt"
	"strings"
	"time"

	"github.com/nwverse/persona/server/internal/assistantwire"
)

// settingKey is the module's persona_settings key; the core keeps what is stored under it (Settings.WeeklyReview).
const settingKey = "assistant.weekly_review"

// defaultSettings are the settings while nothing is stored: not prepared on its own (the owner turns it on), Friday
// 17:00 in the owner's zone, every source.
func defaultSettings() assistantwire.WeeklyReviewSettings {
	return assistantwire.WeeklyReviewSettings{
		Enabled: false, Weekday: 5, Time: "17:00",
		Sources: assistantwire.WeeklyReviewSettingsSources{Todos: true, Assistant: true},
	}
}

// settingsOf is the settings in force for what is stored: the defaults when nothing is, or when what is stored no
// longer reads (a value an older or newer module wrote that this one refuses).
func settingsOf(stored json.RawMessage) assistantwire.WeeklyReviewSettings {
	if len(stored) == 0 {
		return defaultSettings()
	}
	v, err := parseSettings(stored)
	if err != nil {
		return defaultSettings()
	}
	return v
}

// parseSettings reads a whole settings object: every field named, nothing else, each within its range.
func parseSettings(raw json.RawMessage) (assistantwire.WeeklyReviewSettings, error) {
	var v assistantwire.WeeklyReviewSettings
	if err := strictFields(raw, "enabled", "weekday", "time", "sources"); err != nil {
		return v, err
	}
	var top struct {
		Sources json.RawMessage `json:"sources"`
	}
	if err := json.Unmarshal(raw, &top); err != nil {
		return v, err
	}
	if err := strictFields(top.Sources, "todos", "assistant"); err != nil {
		return v, fmt.Errorf("sources: %w", err)
	}
	dec := json.NewDecoder(bytes.NewReader(raw))
	dec.DisallowUnknownFields()
	if err := dec.Decode(&v); err != nil {
		return v, err
	}
	if v.Weekday < 1 || v.Weekday > 7 {
		return v, errors.New("weekday must be 1 (Monday) to 7 (Sunday)")
	}
	if _, ok := clockOf(v.Time); !ok {
		return v, errors.New(`time must be "HH:MM", 00:00 to 23:59`)
	}
	return v, nil
}

// strictFields refuses anything but an object with exactly the named fields.
func strictFields(raw json.RawMessage, names ...string) error {
	var fields map[string]json.RawMessage
	if err := json.Unmarshal(raw, &fields); err != nil || fields == nil {
		return errors.New("must be an object with " + strings.Join(names, ", "))
	}
	for _, n := range names {
		if _, ok := fields[n]; !ok {
			return errors.New(n + " is missing")
		}
	}
	if len(fields) != len(names) {
		return errors.New("only " + strings.Join(names, ", ") + " are allowed")
	}
	return nil
}

// clockOf reads "HH:MM" as minutes after midnight.
func clockOf(s string) (int, bool) {
	t, err := time.Parse("15:04", s)
	if err != nil || len(s) != 5 {
		return 0, false
	}
	return t.Hour()*60 + t.Minute(), true
}

// settingValue is modapi.Setting.Value: the settings in force, as persona_settings shows them.
func settingValue(stored json.RawMessage) json.RawMessage {
	raw, _ := json.Marshal(settingsOf(stored)) // a struct of plain fields: never fails
	return raw
}

// settingCheck is modapi.Setting.Check: a proposed value to store (nil for null, back to the defaults).
func settingCheck(proposed json.RawMessage) (json.RawMessage, error) {
	if len(bytes.TrimSpace(proposed)) == 0 || string(bytes.TrimSpace(proposed)) == "null" {
		return nil, nil
	}
	v, err := parseSettings(proposed)
	if err != nil {
		return nil, err
	}
	raw, _ := json.Marshal(v)
	return raw, nil
}

// settingDescribe is modapi.Setting.Describe: a value in force on one line, for the approval card.
func settingDescribe(value json.RawMessage) string {
	v := settingsOf(value)
	on := "off"
	if v.Enabled {
		on = "on"
	}
	var sources []string
	if v.Sources.Todos {
		sources = append(sources, "todos")
	}
	if v.Sources.Assistant {
		sources = append(sources, "assistant")
	}
	if len(sources) == 0 {
		sources = []string{"none"}
	}
	return fmt.Sprintf("%s, %s %s, sources %s", on, time.Weekday(v.Weekday%7), v.Time, strings.Join(sources, "+"))
}
