package hub

import (
	"context"
	"encoding/json"
	"errors"
	"io"
	"net/http"
	"net/http/httptest"
	"testing"

	"github.com/nwverse/persona/server/internal/proto"
	"github.com/nwverse/persona/server/internal/rpc"
)

// A file a conversation linked that is gone by the time it is opened (#18227): the node answers the read not_found
// with its lookup's words (node readMissing), and every route the file pages read through says 404 not_found, not
// 502 internal, so the apps tell the user it is no longer there instead of asking them to try again later. A node from
// before that answers the same lookup uncoded, which stays the 502 it was.
func TestReadsOfAFileThatIsNotThereAre404(t *testing.T) {
	const words = "lstat /home/me/projects/demo/notes.md: no such file or directory"
	for _, coded := range []bool{true, false} {
		h := newTestHub(t)
		toNode, nodeIn := io.Pipe()
		toHub, hubIn := io.Pipe()
		hubPeer, nodePeer := rpc.New("h", nodeIn), rpc.New("n", hubIn)
		nodePeer.OnRequest = func(context.Context, string, json.RawMessage) (any, error) {
			if coded {
				return nil, &rpc.Error{Code: proto.CodeNotFound, Message: words}
			}
			return nil, errors.New(words)
		}
		ctx, cancel := context.WithCancel(context.Background())
		go hubPeer.Serve(ctx, toHub)
		go nodePeer.Serve(ctx, toNode)
		m := newMachine(h, MachineConfig{ID: "m1", Name: "box"})
		m.peer = hubPeer
		h.byID["m1"] = m
		api := http.NewServeMux()
		h.fileRoutes(api)

		for _, route := range []string{
			"/api/v1/machines/m1/file?path=~/projects/demo/notes.md",
			"/api/v1/machines/m1/file?path=notes.md&cwd=/home/me/projects/demo&stream=1",
			"/api/v1/machines/m1/file/download?path=~/projects/demo/notes.md",
			"/api/v1/machines/m1/file/thumb?path=~/projects/demo/photo.jpg",
			"/api/v1/machines/m1/fs?path=~/projects/demo/gone",
		} {
			rec := httptest.NewRecorder()
			api.ServeHTTP(rec, httptest.NewRequest(http.MethodGet, route, nil))
			var body struct {
				Code      string `json:"code"`
				Error     string `json:"error"`
				Retryable *bool  `json:"retryable"`
			}
			_ = json.Unmarshal(rec.Body.Bytes(), &body)
			switch {
			case coded && (rec.Code != http.StatusNotFound || body.Code != proto.CodeNotFound || body.Error != words ||
				body.Retryable == nil || *body.Retryable):
				t.Errorf("%s, node says not_found: %d %s, want 404 not_found, not retryable, the node's words", route, rec.Code, rec.Body)
			case !coded && (rec.Code != http.StatusBadGateway || body.Code != "internal"):
				t.Errorf("%s, older node: %d %s, want the 502 internal it was", route, rec.Code, rec.Body)
			}
		}
		cancel()
		toNode.Close()
		toHub.Close()
	}
}
