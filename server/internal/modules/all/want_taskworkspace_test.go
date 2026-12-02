//go:build !persona_without_task_workspace && !persona_core_only

package all

func init() { wantModules = append(wantModules, "task-workspace") }
