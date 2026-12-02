//go:build !persona_without_personal_todos && !persona_core_only

package all

func init() { wantModules = append(wantModules, "personal-todos") }
