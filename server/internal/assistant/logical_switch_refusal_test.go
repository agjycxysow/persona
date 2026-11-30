package assistant

import (
	"context"
	"encoding/json"
	"errors"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"

	"github.com/nwverse/persona/server/internal/apierr"
	"github.com/nwverse/persona/server/internal/assistantwire"
	"github.com/nwverse/persona/server/internal/conversationlog"
	"github.com/nwverse/persona/server/internal/db"
	"github.com/nwverse/persona/server/internal/i18n"
	"github.com/nwverse/persona/server/internal/proto"
	"github.com/nwverse/persona/server/internal/rpc"
)

// switchRaceStore is a logical store whose epoch lock can lose to a switch: races times, the switch activates (the
// epoch moves on) between a send's read and its lock; busy, the switch holds the lock for every send.
type switchRaceStore struct {
	*logicalHistoryMemStore
	races int
	busy  bool
	locks int
}

func (st *switchRaceStore) race() error {
	st.lmu.Lock()
	defer st.lmu.Unlock()
	st.locks++
	if st.busy {
		return db.ErrConversationSwitchBusy
	}
	if st.races > 0 {
		st.races--
		st.logical[0].Epoch++
		return db.ErrConversationEpoch
	}
	return nil
}

func (st *switchRaceStore) AcquireConversationLease(ctx context.Context, req db.ConversationLeaseRequest) (*db.ConversationLease, *db.LogicalConversation, error) {
	if err := st.race(); err != nil {
		return nil, nil, err
	}
	return st.logicalHistoryMemStore.AcquireConversationLease(ctx, req)
}

func (st *switchRaceStore) CheckConversationEpoch(ctx context.Context, machine, session string, epoch int64) (*db.LogicalConversation, error) {
	if err := st.race(); err != nil {
		return nil, err
	}
	return st.logicalHistoryMemStore.CheckConversationEpoch(ctx, machine, session, epoch)
}

func switchRaceFixture(t *testing.T, op *db.ConversationSwitch) (*Service, *fakeHub, *switchRaceStore) {
	t.Helper()
	seg := placeholderSegment("seg-1", 1, "server", "switch-chat", "codex", "active")
	seg.Launcher, seg.SourceHistory = "fake-source", "h-switch-1"
	st := &switchRaceStore{logicalHistoryMemStore: newLogicalHistoryMemStore(db.LogicalConversation{
		MachineID: "server", SessionID: "switch-chat", Epoch: 1, History: "logical-switch", Revision: 1,
		Segments: []conversationlog.Segment{seg}, Switch: op,
	})}
	s, f := newQuietServiceOn(t, st)
	f.mu.Lock()
	f.known["switch-chat"] = true
	f.mu.Unlock()
	f.setSessions("server", proto.Session{SessionID: "switch-chat", MachineID: "server", Assistant: true, Status: proto.StatusIdle, Rev: 1})
	f.answerNode("assistant.segment.restore", func(string, json.RawMessage) (any, error) { return map[string]bool{"ok": true}, nil })
	return s, f, st
}

func switchRaceSend(t *testing.T, s *Service) (json.RawMessage, error) {
	t.Helper()
	raw, _ := json.Marshal(map[string]any{"session_id": "switch-chat", "text": "fake owner message", "client_msg_id": "fake-client-1"})
	out, handled, err := s.logicalCall(context.Background(), "server", DeviceAssistantSend, raw)
	if !handled {
		t.Fatal("the logical conversation did not take the send")
	}
	return out, err
}

// A switch that activates between a send's read and its lock does not refuse the owner's message (the 409 a switch
// used to cause): it goes once more at the conversation's new epoch.
func TestLogicalSendRetriesOnceWhenASwitchActivatesUnderIt(t *testing.T) {
	s, f, st := switchRaceFixture(t, nil)
	st.races = 1
	if _, err := switchRaceSend(t, s); err != nil {
		t.Fatalf("a send that met an activation was refused: %v", err)
	}
	if st.locks != 2 {
		t.Fatalf("locks = %d, want the first and one retry", st.locks)
	}
	sent := false
	f.mu.Lock()
	calls := append([]DeviceCall(nil), f.calls...)
	f.mu.Unlock()
	for _, call := range calls {
		sent = sent || call.Method == DeviceAssistantSend && strings.Contains(string(call.Params), "fake owner message")
	}
	if !sent {
		t.Fatal("the retried send never reached the conversation")
	}
	// It retries once only: an epoch that keeps moving is refused, as before.
	st.races = 2
	if _, err := switchRaceSend(t, s); err == nil {
		t.Fatal("a send whose epoch kept moving went through")
	}
}

// A send refused because the conversation's switch held it is a busy refusal (409, kept by the hub), says that the
// conversation is switching, carries a reason and is retryable: never a bare refusal the sender cannot read.
func TestLogicalSendRefusedDuringASwitchSaysSo(t *testing.T) {
	s, _, st := switchRaceFixture(t, &db.ConversationSwitch{OperationID: "fake-op", ExpectedEpoch: 1, Phase: "preparing"})
	st.busy = true
	_, err := switchRaceSend(t, s)
	var re *rpc.Error
	if !errors.As(err, &re) || re.Code != assistantwire.CodeConversationBusy {
		t.Fatalf("refusal = %v, want code busy", err)
	}
	var data map[string]any
	if json.Unmarshal(re.Data, &data) != nil || data["delivered"] != "none" || data["reason"] != logicalSwitchingReason || data["retryable"] != true {
		t.Fatalf("refusal data = %s", re.Data)
	}
	if re.Message != i18n.T(i18n.From(context.Background()), "assistant-conversation_segments.switching") || re.Message == "assistant-conversation_segments.switching" {
		t.Fatalf("refusal message = %q", re.Message)
	}
	w := httptest.NewRecorder()
	apierr.Call(w, err)
	if w.Code != http.StatusConflict {
		t.Fatalf("status = %d, want 409", w.Code)
	}
	var body map[string]any
	if json.Unmarshal(w.Body.Bytes(), &body) != nil || body["code"] != "busy" || body["reason"] != logicalSwitchingReason || body["retryable"] != true || body["delivered"] != "none" || body["error"] == "" {
		t.Fatalf("409 body = %s", w.Body.Bytes())
	}

	// The hub keeps such a refused owner message; its bubble says the conversation is switching.
	kept, err := s.KeepUndelivered(context.Background(), assistantwire.KeepUndeliveredParams{
		MachineID: "server", SessionID: "switch-chat", Code: assistantwire.CodeConversationBusy, Human: true,
		Params: map[string]any{"client_msg_id": "fake-client-1", "text": "fake owner message"},
	})
	if err != nil {
		t.Fatal(err)
	}
	if want := i18n.T(s.appLang(context.Background(), ""), "assistant-undelivered.switch_pending"); kept.Error != want {
		t.Fatalf("kept message says %q, want %q", kept.Error, want)
	}

	// Without a switch, the same lock failure stays the ordinary busy refusal.
	s2, _, st2 := switchRaceFixture(t, nil)
	st2.busy = true
	_, err = switchRaceSend(t, s2)
	if !errors.As(err, &re) || re.Code != assistantwire.CodeConversationBusy || strings.Contains(string(re.Data), logicalSwitchingReason) {
		t.Fatalf("plain busy refusal = %v %s", err, re.Data)
	}
}
