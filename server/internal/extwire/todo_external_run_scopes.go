package extwire

func init() {
	addRouteScopes(map[string]string{
		"PUT /api/v1/todos/{id}/external-run":    ScopeTodosWrite,
		"DELETE /api/v1/todos/{id}/external-run": ScopeTodosWrite,
	})
}
