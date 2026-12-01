package i18n

import (
	"strings"
	"testing"
)

func TestTaskCloseGuidanceVariants(t *testing.T) {
	for _, lang := range Langs {
		t.Run(string(lang), func(t *testing.T) {
			accepted := T(lang, "assistant-todos.close_active_choices_accepted")
			if !strings.Contains(accepted, "user_check") || !strings.Contains(accepted, "needs_user") {
				t.Fatalf("accepted guidance does not distinguish personal verification from needs_user: %q", accepted)
			}
			complete := T(lang, "assistant-todos.close_active_choices")
			if strings.Contains(complete, "user_check") || !strings.Contains(complete, "needs_user") {
				t.Fatalf("complete/cancelled guidance offers an invalid or incomplete recovery: %q", complete)
			}
			leader := T(lang, "assistant-todos.close_active_choices_leader")
			if strings.Contains(leader, "user_check") || !strings.Contains(leader, "needs_user") {
				t.Fatalf("leader guidance does not stay within the leader tool schema: %q", leader)
			}
		})
	}
}
