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
// 17:00 in the owner's zone, every source (health is never one).
func defaultSettings() assistantwire.WeeklyReviewSettings {
	return assistantwire.WeeklyReviewSettings{
		Enabled: false, Weekday: 5, Time: "17:00",
		Sources: assistantwire.WeeklyReviewSettingsSources{
			Todos: true, Assistant: true, Conversations: true, Agents: true, Chats: true, Knowledge: true,
		},
	}
}

// settingsOf is the settings in force for what is stored: the defaults when nothing is, or when what is stored no
// longer reads (a value an older or newer module wrote that this one refuses). A source an older module did not know
// is on, as by default.
func settingsOf(stored json.RawMessage) assistantwire.WeeklyReviewSettings {
	if len(stored) == 0 {
		return defaultSettings()
	}
	v, err := parseSettings(stored, defaultSettings().Sources)
	if err != nil {
		return defaultSettings()
	}
	return v
}

// parseSettings reads a whole settings object: enabled, weekday, time and sources, nothing else, each within its
// range. Within sources a switch this module does not know is ignored (a newer client's), and one left out keeps its
// value in base (an older client's, which knows fewer).
func parseSettings(raw json.RawMessage, base assistantwire.WeeklyReviewSettingsSources) (assistantwire.WeeklyReviewSettings, error) {
	var v assistantwire.WeeklyReviewSettings
	if err := strictFields(raw, "enabled", "weekday", "time", "sources"); err != nil {
		return v, err
	}
	var top struct {
		Enabled bool                       `json:"enabled"`
		Weekday int                        `json:"weekday"`
		Time    string                     `json:"time"`
		Sources map[string]json.RawMessage `json:"sources"`
	}
	dec := json.NewDecoder(bytes.NewReader(raw))
	dec.DisallowUnknownFields()
	if err := dec.Decode(&top); err != nil {
		return v, err
	}
	if top.Sources == nil {
		return v, errors.New("sources must be an object")
	}
	v.Enabled, v.Weekday, v.Time, v.Sources = top.Enabled, top.Weekday, top.Time, base
	for name, on := range map[string]*bool{
		"todos": &v.Sources.Todos, "assistant": &v.Sources.Assistant, "conversations": &v.Sources.Conversations,
		"agents": &v.Sources.Agents, "chats": &v.Sources.Chats, "knowledge": &v.Sources.Knowledge,
	} {
		raw, ok := top.Sources[name]
		if !ok {
			continue
		}
		if err := json.Unmarshal(raw, on); err != nil {
			return v, fmt.Errorf("sources.%s must be true or false", name)
		}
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
	v, err := parseSettings(proposed, defaultSettings().Sources)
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
	for _, src := range []struct {
		name string
		on   bool
	}{
		{"todos", v.Sources.Todos}, {"assistant", v.Sources.Assistant}, {"conversations", v.Sources.Conversations},
		{"agents", v.Sources.Agents}, {"chats", v.Sources.Chats}, {"knowledge", v.Sources.Knowledge},
	} {
		if src.on {
			sources = append(sources, src.name)
		}
	}
	if len(sources) == 0 {
		sources = []string{"none"}
	}
	return fmt.Sprintf("%s, %s %s, sources %s", on, time.Weekday(v.Weekday%7), v.Time, strings.Join(sources, "+"))
}
