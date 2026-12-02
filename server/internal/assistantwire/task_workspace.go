package assistantwire

// TaskWorkspacePath is the module's manager-local route prefix.
const TaskWorkspacePath = "/api/v1/modules/task-workspace"

func init() {
	Routes = append(Routes,
		"GET "+TaskWorkspacePath+"/health",
		"GET "+TaskWorkspacePath+"/capabilities",
	)
}
