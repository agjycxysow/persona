package hub

import (
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"os"
	"slices"
	"testing"

	"github.com/nwverse/persona/server/internal/assistantwire"
)

func TestTodoBoardWireFixtures(t *testing.T) {
	raw, err := os.ReadFile("../../../spec/fixtures/todo-board/cases.json")
	if err != nil {
		t.Fatal(err)
	}
	var fixtures struct {
		Cases []struct {
			Name  string `json:"name"`
			Input struct {
				List     json.RawMessage            `json:"list"`
				Managers map[string]json.RawMessage `json:"managers"`
			} `json:"input"`
			Expected struct {
				List      json.RawMessage `json:"list"`
				Decisions json.RawMessage `json:"decision_groups"`
				Write     json.RawMessage `json:"write"`
			} `json:"expected"`
		} `json:"cases"`
	}
	decodeTodoBoardFixture(t, raw, &fixtures)
	for _, c := range fixtures.Cases {
		switch c.Name {
		case "merged_managers":
			t.Run(c.Name, func(t *testing.T) {
				answers := []listAnswer{
					listOf("assistant", http.StatusOK, string(c.Input.Managers["assistant"])),
					listOf("m-0c0c0c", http.StatusOK, string(c.Input.Managers["m-0c0c0c"])),
				}
				read := func(answers []listAnswer) *httptest.ResponseRecorder {
					t.Helper()
					w := httptest.NewRecorder()
					writeTaggedList(w, httptest.NewRequest(http.MethodGet, "/api/v1/todos", nil), "todos", answers, todoListSums(answers))
					if w.Code != http.StatusOK || w.Header().Get("ETag") == "" {
						t.Fatalf("GET /api/v1/todos: %d %s", w.Code, w.Body.String())
					}
					return w
				}
				got := read(answers)
				var fields map[string]json.RawMessage
				decodeTodoBoardFixture(t, got.Body.Bytes(), &fields)
				var scoped map[string]json.RawMessage
				decodeTodoBoardFixture(t, fields["boards_by_manager"], &scoped)
				if len(scoped) != len(c.Input.Managers) {
					t.Fatalf("wrong scoped boards: %v", scoped)
				}
				for id, manager := range c.Input.Managers {
					var input struct {
						Board json.RawMessage `json:"board"`
					}
					decodeTodoBoardFixture(t, manager, &input)
					assertTodoBoardFixtureJSON(t, scoped[id], input.Board)
				}
				delete(fields, "boards_by_manager")
				assertTodoBoardFixtureJSON(t, marshalTodoBoardFixture(t, fields), c.Expected.List)
				if got.Header().Get("ETag") != read(answers).Header().Get("ETag") {
					t.Fatal("repeat merged read changed the ETag")
				}

				var only struct {
					Board json.RawMessage `json:"board"`
				}
				decodeTodoBoardFixture(t, c.Input.Managers["m-0c0c0c"], &only)
				older := listOf("assistant", http.StatusOK, `{"todos":[]}`)
				decodeTodoBoardFixture(t, read([]listAnswer{older, answers[1]}).Body.Bytes(), &fields)
				assertTodoBoardFixtureJSON(t, fields["board"], only.Board)
				var single map[string]json.RawMessage
				decodeTodoBoardFixture(t, read(answers[:1]).Body.Bytes(), &single)
				if single["boards_by_manager"] != nil {
					t.Fatal("a scoped read returned the multi-manager map")
				}
				assertTodoBoardFixtureJSON(t, single["board"], scoped["assistant"])

				var decisions assistantwire.TodoDecisionGroupsResponse
				decodeTodoBoardFixture(t, c.Expected.Decisions, &decisions)
				if decisions.TotalPending != 1 || !slices.Contains(decisions.Groups[0].TodoIds, "todo_a_decision") {
					t.Fatalf("wrong decision group: %+v", decisions)
				}
				assertTodoBoardFixtureJSON(t, marshalTodoBoardFixture(t, decisions), c.Expected.Decisions)
				var delta assistantwire.TodoWriteDelta
				decodeTodoBoardFixture(t, c.Expected.Write, &delta)
				if delta.Counts.Todo != -1 || delta.Summary.PrimaryWait.TargetKind != assistantwire.TodoWaitTargetKindPullRequest {
					t.Fatalf("incorrect write delta: %+v", delta)
				}
				assertTodoBoardFixtureJSON(t, marshalTodoBoardFixture(t, delta), c.Expected.Write)
			})
		case "future_enums":
			t.Run(c.Name, func(t *testing.T) {
				var list struct {
					assistantwire.TodoBoardRead
					Todos []struct {
						RepoGate       assistantwire.RepoGate            `json:"repo_gate"`
						PrimaryWait    assistantwire.TodoPrimaryWait     `json:"primary_wait"`
						ActiveBlockers []assistantwire.TodoActiveBlocker `json:"active_blockers"`
					} `json:"todos"`
				}
				decodeTodoBoardFixture(t, c.Input.List, &list)
				if group := list.Board.StatusGroups[0]; group.Key.Valid() {
					t.Fatalf("accepted an unknown board section as known: %q", group.Key)
				}
				if row := list.Todos[0]; row.RepoGate.State.Valid() || row.PrimaryWait.TargetKind.Valid() || row.ActiveBlockers[0].Kind.Valid() {
					t.Fatalf("accepted a future row enum as known: %+v", row)
				}
				var fields map[string]json.RawMessage
				decodeTodoBoardFixture(t, c.Input.List, &fields)
				assertTodoBoardFixtureJSON(t, marshalTodoBoardFixture(t, list.Board), fields["board"])
				var rows []map[string]json.RawMessage
				decodeTodoBoardFixture(t, fields["todos"], &rows)
				assertTodoBoardFixtureJSON(t, marshalTodoBoardFixture(t, list.Todos[0].RepoGate), rows[0]["repo_gate"])
				assertTodoBoardFixtureJSON(t, marshalTodoBoardFixture(t, list.Todos[0].PrimaryWait), rows[0]["primary_wait"])
				assertTodoBoardFixtureJSON(t, marshalTodoBoardFixture(t, list.Todos[0].ActiveBlockers), rows[0]["active_blockers"])
			})
		}
	}
}

func decodeTodoBoardFixture(t *testing.T, raw []byte, out any) {
	t.Helper()
	if err := json.Unmarshal(raw, out); err != nil {
		t.Fatal(err)
	}
}

func marshalTodoBoardFixture(t *testing.T, value any) []byte {
	t.Helper()
	data, err := json.Marshal(value)
	if err != nil {
		t.Fatal(err)
	}
	return data
}

func assertTodoBoardFixtureJSON(t *testing.T, got, want []byte) {
	t.Helper()
	if !sameJSONValue(string(got), string(want)) {
		t.Errorf("wire output differs from the shared fixture:\ngot %s\nwant %s", got, want)
	}
}
