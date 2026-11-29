package prompts

import (
	"encoding/json"
	"slices"
	"testing"
)

func TestExecutionPoolToolSchemas(t *testing.T) {
	for _, name := range []string{"agent_start", "task_plan"} {
		for _, lang := range []string{"en", "zh-Hans", "ja"} {
			type schema struct {
				Required   []string
				Properties map[string]json.RawMessage
			}
			var s schema
			if err := json.Unmarshal(Tool(name, lang).InputSchema, &s); err != nil {
				t.Fatal(err)
			}
			if name == "task_plan" {
				var tasks struct{ Items schema }
				if err := json.Unmarshal(s.Properties["tasks"], &tasks); err != nil {
					t.Fatal(err)
				}
				s = tasks.Items
			}
			var pool struct{ Type, Description string }
			if err := json.Unmarshal(s.Properties["pool"], &pool); err != nil || pool.Type != "string" || pool.Description == "" || slices.Contains(s.Required, "machine") {
				t.Errorf("%s/%s: pool=%+v, required=%v, err=%v", name, lang, pool, s.Required, err)
			}
		}
	}
}
