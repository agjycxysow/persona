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
		text := RenderRuntimeStepDesyncContinue(language, []string{"mcp_github_search", "run_command"}, false)
		if !strings.Contains(text, want) {
			t.Fatalf("%q: %q does not contain %q", language, text, want)
		}
		bare := RenderRuntimeStepDesyncContinue(language, nil, false)
		if strings.Contains(bare, "mcp_github_search") || strings.Contains(bare, "：。") || strings.Contains(bare, ": .") {
			t.Fatalf("%q without tools: %q", language, bare)
		}
	}
}

// A collision (two runtime processes on one conversation: the expected step already ran, or a planner response took
// its place) names no tools and asks the model to check what already happened before it repeats side effects.
func TestRuntimeStepDesyncCollisionContinue(t *testing.T) {
	for language, want := range map[string][]string{
		"":        {"执行了两次", "先核实实际状态", "有副作用的调用"},
		"English": {"may have run twice or out of order", "First check the actual state", "calls with side effects"},
		"日本語":     {"二重に", "まず実際の状態", "副作用のある呼び出し"},
	} {
		text := RenderRuntimeStepDesyncContinue(language, []string{"run_command"}, true)
		for _, w := range want {
			if !strings.Contains(text, w) {
				t.Fatalf("%q: %q does not contain %q", language, text, w)
			}
		}
		if strings.Contains(text, "run_command") || strings.Contains(text, "did not run") || strings.Contains(text, "没有执行") {
			t.Fatalf("%q: a collision names tools as not run: %q", language, text)
		}
		if plain := RenderRuntimeStepDesyncContinue(language, nil, false); strings.Contains(plain, want[0]) {
			t.Fatalf("%q: the cancelled variant reads as a collision: %q", language, plain)
		}
	}
}
