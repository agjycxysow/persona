package hub

import (
	"context"
	"encoding/json"
	"net"
	"net/http"
	"net/http/httptest"
	"slices"
	"strings"
	"sync"
	"sync/atomic"
	"testing"

	"github.com/nwverse/persona/server/internal/assistantwire"
	"github.com/nwverse/persona/server/internal/devicewire"
	"github.com/nwverse/persona/server/internal/extwire"
	"github.com/nwverse/persona/server/internal/i18n"
	"github.com/nwverse/persona/server/internal/proto"
	"github.com/nwverse/persona/server/internal/rpc"
)

func TestStartSessionWithPoolParentAndLinks(t *testing.T) {
	h := newTestHub(t)
	h.store = newMemStore()
	m := newMachine(h, MachineConfig{
		ID:        "box",
		Name:      "Studio Mac",
		Launchers: []assistantwire.ConfiguredLauncher{{Name: "claude", AgentType: "claude"}},
	})
	m.managed = true
	m.connected = true
	m.peer = &busNode{h: h, id: "box", done: make(chan struct{})}
	registerMachine(h, m)

	h.bus.idents = &memIdents{}
	mux := http.NewServeMux()
	h.busRoutes(mux)
	srv := httptest.NewServer(mux)
	t.Cleanup(srv.Close)
	token, err := h.createBusToken(context.Background(), assistantwire.AssistantID, "Test manager")
	if err != nil {
		t.Fatal(err)
	}

	var mu sync.Mutex
	var gotResolve assistantwire.ExecutionPoolResolveParams
	var gotNodeParams map[string]any
	var gotLinks assistantwire.EntitySessionLinksParams

	manager := connectGuardManagerWith(t, srv.URL, assistantwire.AssistantID, token, func(method string, raw json.RawMessage) (any, error) {
		switch method {
		case assistantwire.MethodExecutionPoolResolve:
			var p assistantwire.ExecutionPoolResolveParams
			if err := json.Unmarshal(raw, &p); err != nil {
				return nil, err
			}
			mu.Lock()
			gotResolve = p
			mu.Unlock()
			return proto.ExecutionPoolResolveResult{
				PoolID:      "coding-pool",
				Kind:        proto.ExecutionPoolNode,
				Machine:     "box",
				ResolvedCwd: p.Request.MachineDirs["box"],
				Launcher:    "claude",
				Spec: proto.ExecutionSpec{
					Runtime: "claude",
					Channel: "native:claude",
					Model:   "claude-sonnet-4-6",
					Effort:  "high",
				},
				Verdict: proto.CombinationVerdict{Level: proto.CombinationAllowed, Recommended: true},
			}, nil
		case assistantwire.MethodAgentStartParams:
			var p assistantwire.AgentStartParams
			_ = json.Unmarshal(raw, &p)
			return map[string]any{"params": p.Params}, nil
		case devicewire.MethodCall:
			var call devicewire.NodeCall
			if err := json.Unmarshal(raw, &call); err != nil {
				return nil, err
			}
			if call.Method == "session.start" {
				var params map[string]any
				_ = json.Unmarshal(call.Params, &params)
				mu.Lock()
				gotNodeParams = params
				mu.Unlock()
				return map[string]any{
					"session": proto.Session{
						SessionID: "sess-pool-1",
						MachineID: "box",
						Cwd:       "/Users/dev/code/persona",
						Agent:     "claude",
						Launcher:  "claude",
						Model:     "claude-sonnet-4-6",
						State:     proto.StateWorking,
					},
				}, nil
			}
			return map[string]any{}, nil
		case assistantwire.MethodEntitySessionLinks:
			var p assistantwire.EntitySessionLinksParams
			if err := json.Unmarshal(raw, &p); err != nil {
				return nil, err
			}
			mu.Lock()
			gotLinks = p
			mu.Unlock()
			return map[string]any{"ok": true}, nil
		default:
			return map[string]any{}, nil
		}
	})
	poolManagerHello(t, manager, proto.FeatureExecutionPools, proto.FeatureEntityLinks)
	h.devices.mu.Lock()
	h.devices.upOpen = map[string]bool{devicesOwner: true}
	h.devices.mu.Unlock()

	// Caller omits machine_id and cwd; Core resolves both via pool + machine_dirs and attaches parent + peer link.
	body := `{
		"pool": "coding-pool",
		"machine_dirs": {"box": "/Users/dev/code/persona"},
		"parent": "session:devbox/root-1",
		"links": [{"peer": "resource:rfc-pools", "relation": "references"}],
		"prompt": "run tests"
	}`
	req := httptest.NewRequest(http.MethodPost, "/api/v1/sessions", strings.NewReader(body))
	req = req.WithContext(context.WithValue(req.Context(), principalKey{}, principal{Role: roleFull}))
	w := httptest.NewRecorder()
	h.startSession(w, req)
	if w.Code != http.StatusOK {
		t.Fatalf("POST /api/v1/sessions with pool: %d %s", w.Code, w.Body.String())
	}

	mu.Lock()
	defer mu.Unlock()
	if gotResolve.Request.Pool != "coding-pool" || gotResolve.Request.MachineDirs["box"] != "/Users/dev/code/persona" {
		t.Fatalf("unexpected pool resolve request: %+v", gotResolve)
	}
	if gotNodeParams["cwd"] != "/Users/dev/code/persona" || gotNodeParams["launcher"] != "claude" || gotNodeParams["model"] != "claude-sonnet-4-6" {
		t.Fatalf("unexpected node session.start params: %+v", gotNodeParams)
	}
	for _, forbidden := range []string{"pool", "machine_dirs", "allowed_machines", "sticky_machine", "parent", "links"} {
		if _, exists := gotNodeParams[forbidden]; exists {
			t.Fatalf("node session.start must not receive %q: %+v", forbidden, gotNodeParams)
		}
	}
	if gotLinks.Session != proto.SessionEntityRef("box", "sess-pool-1") || len(gotLinks.Links) != 2 {
		t.Fatalf("expected 2 initial links attached to box/sess-pool-1, got %+v", gotLinks)
	}
	if gotLinks.Links[0].Peer != "session:devbox/root-1" || gotLinks.Links[0].Direction != "from" || gotLinks.Links[0].Relation != proto.EntityLinkParent {
		t.Fatalf("expected parent link first, got %+v", gotLinks.Links[0])
	}
}

func TestStartSessionWithPoolDualMachineRoutingAndConflict(t *testing.T) {
	h := newTestHub(t)
	h.store = newMemStore()

	machineA := newMachine(h, MachineConfig{
		ID:        "machine-a",
		Name:      "Machine A",
		Launchers: []assistantwire.ConfiguredLauncher{{Name: "launcher-a", AgentType: "claude"}},
	})
	machineA.managed = true
	machineA.connected = true
	machineA.peer = &busNode{h: h, id: "machine-a", done: make(chan struct{})}
	registerMachine(h, machineA)

	machineB := newMachine(h, MachineConfig{
		ID:        "machine-b",
		Name:      "Machine B",
		Launchers: []assistantwire.ConfiguredLauncher{{Name: "launcher-b", AgentType: "claude"}},
	})
	machineB.managed = true
	machineB.connected = true
	machineB.peer = &busNode{h: h, id: "machine-b", done: make(chan struct{})}
	registerMachine(h, machineB)

	h.bus.idents = &memIdents{}
	mux := http.NewServeMux()
	h.busRoutes(mux)
	srv := httptest.NewServer(mux)
	t.Cleanup(srv.Close)
	token, err := h.createBusToken(context.Background(), assistantwire.AssistantID, "Test manager")
	if err != nil {
		t.Fatal(err)
	}

	var mu sync.Mutex
	var resolveCalls []assistantwire.ExecutionPoolResolveParams
	var startedMachine string
	var startedParams map[string]any

	manager := connectGuardManagerWith(t, srv.URL, assistantwire.AssistantID, token, func(method string, raw json.RawMessage) (any, error) {
		switch method {
		case assistantwire.MethodExecutionPoolResolve:
			var p assistantwire.ExecutionPoolResolveParams
			if err := json.Unmarshal(raw, &p); err != nil {
				return nil, err
			}
			mu.Lock()
			resolveCalls = append(resolveCalls, p)
			mu.Unlock()
			// Simulate a pool where only machine-b is runnable.
			return proto.ExecutionPoolResolveResult{
				PoolID:      "coding-pool",
				Kind:        proto.ExecutionPoolNode,
				Machine:     "machine-b",
				ResolvedCwd: p.Request.MachineDirs["machine-b"],
				Launcher:    "launcher-b",
				Spec: proto.ExecutionSpec{
					Runtime: "claude",
					Channel: "gw",
					Model:   "claude-sonnet-4-6",
				},
				Verdict: proto.CombinationVerdict{Level: proto.CombinationAllowed, Recommended: true},
			}, nil
		case assistantwire.MethodAgentStartParams:
			var p assistantwire.AgentStartParams
			_ = json.Unmarshal(raw, &p)
			return map[string]any{"params": p.Params}, nil
		case devicewire.MethodCall:
			var call devicewire.NodeCall
			if err := json.Unmarshal(raw, &call); err != nil {
				return nil, err
			}
			if call.Method == "session.start" {
				var params map[string]any
				_ = json.Unmarshal(call.Params, &params)
				mu.Lock()
				startedMachine = call.MachineID
				startedParams = params
				mu.Unlock()
				return map[string]any{
					"session": proto.Session{
						SessionID: "sess-b-1",
						MachineID: call.MachineID,
						Cwd:       params["cwd"].(string),
						Agent:     "claude",
						Launcher:  params["launcher"].(string),
						Model:     "claude-sonnet-4-6",
						State:     proto.StateWorking,
					},
				}, nil
			}
			return map[string]any{}, nil
		default:
			return map[string]any{}, nil
		}
	})
	poolManagerHello(t, manager, proto.FeatureExecutionPools, proto.FeatureEntityLinks)
	h.devices.mu.Lock()
	h.devices.upOpen = map[string]bool{devicesOwner: true}
	h.devices.mu.Unlock()

	t.Run("sticky preference A routes cleanly to ready machine B with B checkout and launcher", func(t *testing.T) {
		mu.Lock()
		resolveCalls = nil
		startedMachine = ""
		startedParams = nil
		mu.Unlock()

		body := `{
			"pool": "coding-pool",
			"sticky_machine": "machine-a",
			"machine_dirs": {"machine-a": "/checkout/a", "machine-b": "/checkout/b"},
			"prompt": "run tests"
		}`
		req := httptest.NewRequest(http.MethodPost, "/api/v1/sessions", strings.NewReader(body))
		req = req.WithContext(context.WithValue(req.Context(), principalKey{}, principal{Role: roleFull}))
		w := httptest.NewRecorder()
		h.startSession(w, req)
		if w.Code != http.StatusOK {
			t.Fatalf("expected 200, got %d %s", w.Code, w.Body.String())
		}

		mu.Lock()
		defer mu.Unlock()
		if len(resolveCalls) != 1 {
			t.Fatalf("expected 1 resolve call, got %d", len(resolveCalls))
		}
		if resolveCalls[0].Request.StickyMachine != "machine-a" || len(resolveCalls[0].Request.AllowedMachines) != 0 {
			t.Fatalf("expected sticky preference machine-a without locking allowed_machines, got %+v", resolveCalls[0].Request)
		}
		if startedMachine != "machine-b" {
			t.Fatalf("expected session.start on machine-b, got %q", startedMachine)
		}
		if startedParams["cwd"] != "/checkout/b" || startedParams["launcher"] != "launcher-b" {
			t.Fatalf("expected machine-b checkout and launcher, got %+v", startedParams)
		}
	})

	t.Run("explicit machine_id A conflicts with allowed_machines B before start", func(t *testing.T) {
		mu.Lock()
		resolveCalls = nil
		startedMachine = ""
		startedParams = nil
		mu.Unlock()

		body := `{
			"pool": "coding-pool",
			"machine_id": "machine-a",
			"allowed_machines": ["machine-b"],
			"machine_dirs": {"machine-a": "/checkout/a", "machine-b": "/checkout/b"},
			"prompt": "run tests"
		}`
		req := httptest.NewRequest(http.MethodPost, "/api/v1/sessions", strings.NewReader(body))
		req = req.WithContext(context.WithValue(req.Context(), principalKey{}, principal{Role: roleFull}))
		w := httptest.NewRecorder()
		h.startSession(w, req)
		if w.Code != http.StatusBadRequest {
			t.Fatalf("expected 400 conflict, got %d %s", w.Code, w.Body.String())
		}

		mu.Lock()
		defer mu.Unlock()
		if len(resolveCalls) != 0 {
			t.Fatalf("expected no resolve call on conflicting machine_id/allowed_machines, got %+v", resolveCalls)
		}
		if startedMachine != "" {
			t.Fatalf("expected no session.start on conflict, got %q (%+v)", startedMachine, startedParams)
		}
	})

	t.Run("explicit machine_id A rejects mismatched resolved machine B before start", func(t *testing.T) {
		mu.Lock()
		resolveCalls = nil
		startedMachine = ""
		startedParams = nil
		mu.Unlock()

		body := `{
			"pool": "coding-pool",
			"machine_id": "machine-a",
			"machine_dirs": {"machine-a": "/checkout/a", "machine-b": "/checkout/b"},
			"prompt": "run tests"
		}`
		req := httptest.NewRequest(http.MethodPost, "/api/v1/sessions", strings.NewReader(body))
		req = req.WithContext(context.WithValue(req.Context(), principalKey{}, principal{Role: roleFull}))
		w := httptest.NewRecorder()
		h.startSession(w, req)
		if w.Code != http.StatusBadRequest {
			t.Fatalf("expected 400 mismatch, got %d %s", w.Code, w.Body.String())
		}

		mu.Lock()
		defer mu.Unlock()
		if len(resolveCalls) != 1 || len(resolveCalls[0].Request.AllowedMachines) != 1 || resolveCalls[0].Request.AllowedMachines[0] != "machine-a" {
			t.Fatalf("expected allowed_machines locked to [machine-a], got %+v", resolveCalls)
		}
		if startedMachine != "" {
			t.Fatalf("expected no session.start when resolved machine mismatches machine_id, got %q", startedMachine)
		}
	})
}

// A pool is its manager's: a start that names a manager has that manager resolve it, not the default one, which may
// keep another pool of the same name on other computers.
func TestStartSessionResolvesThePoolOnTheRequestsManager(t *testing.T) {
	h := newTestHub(t)
	h.store = newMemStore()
	h.bus.idents = &memIdents{}
	mux := http.NewServeMux()
	h.busRoutes(mux)
	srv := httptest.NewServer(mux)
	t.Cleanup(srv.Close)

	var mu sync.Mutex
	asked := map[string]int{}
	answer := func(id string) func(string, json.RawMessage) (any, error) {
		return func(method string, _ json.RawMessage) (any, error) {
			if method != assistantwire.MethodExecutionPoolResolve {
				return map[string]any{}, nil
			}
			mu.Lock()
			asked[id]++
			mu.Unlock()
			return proto.ExecutionPoolResolveResult{PoolID: "coding", Kind: proto.ExecutionPoolNode,
				Verdict: proto.CombinationVerdict{Level: proto.CombinationBlocked}}, nil
		}
	}
	const other = "m-0b0b0b"
	poolManagerHello(t, connectGuardManager(t, h, srv.URL, assistantwire.AssistantID, answer(assistantwire.AssistantID)), proto.FeatureExecutionPools)
	poolManagerHello(t, connectGuardManager(t, h, srv.URL, other, answer(other)), proto.FeatureExecutionPools)

	start := func(manager string) int {
		req := httptest.NewRequest(http.MethodPost, "/api/v1/sessions", strings.NewReader(`{"pool":"coding","prompt":"go"}`))
		if manager != "" {
			req.Header.Set(assistantwire.ManagerHeader, manager)
		}
		req = req.WithContext(context.WithValue(req.Context(), principalKey{}, principal{Role: roleFull}))
		w := httptest.NewRecorder()
		h.startSession(w, req)
		return w.Code
	}
	count := func(id string) int {
		mu.Lock()
		defer mu.Unlock()
		return asked[id]
	}
	// Both managers answer "nothing is ready", so each start ends at 400 once its manager was asked.
	if code := start(""); code != http.StatusBadRequest || count(assistantwire.AssistantID) != 1 || count(other) != 0 {
		t.Fatalf("a start naming no manager: %d, asked %v", code, asked)
	}
	if code := start(other); code != http.StatusBadRequest || count(other) != 1 || count(assistantwire.AssistantID) != 1 {
		t.Fatalf("a start naming %s: %d, asked %v", other, code, asked)
	}
	if code := start("m-0c0c0c"); code != http.StatusNotFound || count(other) != 1 || count(assistantwire.AssistantID) != 1 {
		t.Fatalf("a start naming a manager the hub does not know: %d, asked %v", code, asked)
	}
}

func poolManagerHello(t *testing.T, manager *guardManager, capabilities ...string) {
	t.Helper()
	if err := manager.call(t, busHello, map[string]any{"id": manager.id, "capabilities": capabilities}, nil); err != nil {
		t.Fatal(err)
	}
}

func TestExecutionPoolFeaturesFollowDefaultManager(t *testing.T) {
	h := newTestHub(t)
	const pools, links = proto.FeatureExecutionPools, proto.FeatureEntityLinks
	both := []string{pools, links}
	h.keepExtReport("extension", &extwire.Report{Features: both})
	other := helloManager(t, h, "m-0b0b0b")
	other.presence.Capabilities = both
	wantFeatures(t, "only other manager and extension", h.features(), nil, both)
	m := helloManager(t, h, assistantwire.AssistantID, both...)
	for _, caps := range [][]string{nil, {pools}, {links}, both} {
		m.presence.Capabilities = caps
		got := h.features()
		for _, feature := range both {
			if slices.Contains(got, feature) != slices.Contains(caps, feature) {
				t.Errorf("manager capabilities %v: feature %s listed=%v", caps, feature, slices.Contains(got, feature))
			}
		}
	}
	managerGone(h, assistantwire.AssistantID)
	wantFeatures(t, "default disconnected", h.features(), nil, both)
}

func TestStartSessionPoolAdmission(t *testing.T) {
	const pool = proto.FeatureExecutionPools
	for _, tc := range []struct {
		name, body             string
		caps                   []string
		saturated              bool
		status                 int
		code                   string
		resolves, fits, starts int32
	}{
		{"missing pool launcher", `{"pool":"coding"}`, []string{pool}, false, 400, "", 1, 1, 0},
		{"manager returned a replacement", `{"pool":"coding","machine_id":"machine"}`, []string{pool}, false, 409, proto.CodeLauncherMissing, 1, 1, 0},
		{"ordinary start swaps", `{"machine_id":"machine","launcher":"codex"}`, nil, false, 200, "", 0, 1, 1},
		{"caller launcher overrides pool", `{"pool":"coding","launcher":"codex"}`, []string{pool}, false, 200, "", 1, 1, 1},
		{"saturated", `{"pool":"coding"}`, []string{pool}, true, 409, "pool_saturated", 1, 0, 0},
		{"older pool manager", `{"pool":"coding"}`, []string{proto.FeatureEntityLinks}, false, 409, "manager_outdated", 0, 0, 0},
		{"older links manager", `{"machine_id":"machine","links":[{"peer":"ext:board/card"}]}`, []string{pool}, false, 409, "manager_outdated", 0, 0, 0},
		{"older parent manager", `{"machine_id":"machine","parent":"session:machine/root"}`, []string{pool}, false, 409, "manager_outdated", 0, 0, 0},
	} {
		t.Run(tc.name, func(t *testing.T) {
			h := newTestHub(t)
			var resolves, fits, starts atomic.Int32
			startReceiptNode(t, h, func(_ context.Context, raw json.RawMessage) (any, error) {
				starts.Add(1)
				var in struct{ Launcher string }
				if err := json.Unmarshal(raw, &in); err != nil || in.Launcher != "codex-cpa" {
					t.Errorf("node launcher: %s, %v", raw, err)
				}
				return map[string]any{"session": proto.Session{SessionID: "created"}}, nil
			})
			left, right := net.Pipe()
			t.Cleanup(func() { left.Close(); right.Close() })
			hub, manager := rpc.New("h", left), rpc.New("m", right)
			manager.OnRequest = func(_ context.Context, method string, raw json.RawMessage) (any, error) {
				switch method {
				case assistantwire.MethodExecutionPoolResolve:
					resolves.Add(1)
					return proto.ExecutionPoolResolveResult{Machine: "machine", PoolName: "Coding", Launcher: "codex", Saturated: tc.saturated,
						Kind: proto.ExecutionPoolNode, Verdict: proto.CombinationVerdict{Level: proto.CombinationAllowed}}, nil
				case assistantwire.MethodAgentStartParams:
					fits.Add(1)
					var p assistantwire.AgentStartParams
					if err := json.Unmarshal(raw, &p); err != nil {
						return nil, err
					}
					if p.Params["require_launcher"] == true && tc.code != proto.CodeLauncherMissing {
						return nil, &rpc.Error{Code: assistantwire.CodeBadRequest, Message: "Launcher codex is unavailable"}
					}
					p.Params["launcher"] = "codex-cpa"
					return map[string]any{"params": p.Params}, nil
				}
				return nil, nil
			}
			go hub.Serve(t.Context(), left)
			go manager.Serve(t.Context(), right)
			h.bus.current = map[string]*busConn{assistantwire.AssistantID: {peer: hub,
				presence: busPresence{ID: assistantwire.AssistantID, Capabilities: tc.caps}}}
			r := httptest.NewRequest(http.MethodPost, "/api/v1/sessions", strings.NewReader(tc.body))
			r = r.WithContext(context.WithValue(r.Context(), principalKey{}, principal{Role: roleFull}))
			w := httptest.NewRecorder()
			h.startSession(inboxLocaleWriter{w, i18n.En}, r)
			var body struct{ Code, Error string }
			if err := json.Unmarshal(w.Body.Bytes(), &body); err != nil {
				t.Fatal(err)
			}
			if w.Code != tc.status || tc.code != "" && body.Code != tc.code || resolves.Load() != tc.resolves || fits.Load() != tc.fits || starts.Load() != tc.starts {
				t.Errorf("HTTP %d %s; resolve/fit/start = %d/%d/%d", w.Code, w.Body, resolves.Load(), fits.Load(), starts.Load())
			}
			if tc.saturated && body.Error != "Coding is already running its maximum number of tasks. Try again when one finishes." {
				t.Errorf("saturation message = %q", body.Error)
			}
		})
	}
}
