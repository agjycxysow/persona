package prompts

import (
	"strings"
	"testing"
)

// The runtime step desync continuation (#18239) names the tools that did not run in every language, and only their names.
func TestRuntimeStepDesyncContinue(t *testing.T) {
	for language, want := range map[string]string{
		"":        "被 Agent 运行时自己取消了，没有执行：mcp_github_search, run_command。",
		"English": "they did not run: mcp_github_search, run_command.",
		"日本語":     "実行されていません：mcp_github_search, run_command。",
	} {
		text := RenderRuntimeStepDesyncContinue(language, []string{"mcp_github_search", "run_command"})
		if !strings.Contains(text, want) {
			t.Fatalf("%q: %q does not contain %q", language, text, want)
		}
		bare := RenderRuntimeStepDesyncContinue(language, nil)
		if strings.Contains(bare, "mcp_github_search") || strings.Contains(bare, "：。") || strings.Contains(bare, ": .") {
			t.Fatalf("%q without tools: %q", language, bare)
		}
	}
}
