//go:build !persona_without_personal_todos && !persona_core_only

package all

import personaltodos "github.com/nwverse/persona/server/internal/modules/personal-todos"

func init() { modules = append(modules, personaltodos.Module{}) }
