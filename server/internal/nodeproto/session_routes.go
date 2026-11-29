package nodeproto

// SessionRoutes: the node attaches `routes` to any session row reachable through more than one Persona-side route
// (connected runtimes, Codex app-server instances, or terminal hosts) and lists those multi-route sessions in the
// computer's Doctor (#12604). A row with a single route omits `routes`, so single-route lists stay byte-identical.
const SessionRoutes = "session_routes_v1"

func init() { Announced = append(Announced, SessionRoutes) }
