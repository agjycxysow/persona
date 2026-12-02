//go:build !persona_without_task_workspace && !persona_core_only

package all

import taskworkspace "github.com/nwverse/persona/server/internal/modules/task-workspace"

func init() { modules = append(modules, taskworkspace.Module{}) }
