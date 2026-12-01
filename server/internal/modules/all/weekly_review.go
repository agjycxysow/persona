//go:build !persona_without_weekly_review && !persona_core_only

package all

import weeklyreview "github.com/nwverse/persona/server/internal/modules/weekly-review"

func init() { modules = append(modules, weeklyreview.Module{}) }
