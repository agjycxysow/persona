package assistant

import (
	"encoding/json"
	"errors"
	"net/http"

	"github.com/nwverse/persona/server/internal/apierr"
	"github.com/nwverse/persona/server/internal/assistantwire"
	"github.com/nwverse/persona/server/internal/i18n"
	"github.com/nwverse/persona/server/internal/rpc"
)

func (s *Service) patchMemoryCard(w http.ResponseWriter, r *http.Request) {
	if !fullRole(r) {
		apierr.Write(w, http.StatusForbidden, i18n.Err("http-status.forbidden"))
		return
	}
	var edit assistantwire.MemoryEdit
	in := json.NewDecoder(http.MaxBytesReader(w, r.Body, 4<<20))
	if err := in.Decode(&edit); err != nil || edit.Revision == "" {
		apierr.WriteCode(w, http.StatusBadRequest, assistantwire.MemoryEditInvalid, i18n.Err("assistant-memory.invalid"))
		return
	}
	var out json.RawMessage
	err := s.memory(r.Context(), map[string]any{
		"op": "edit", "name": r.PathValue("name"), "edit": edit, "space": r.URL.Query().Get("space"),
	}, &out)
	if err != nil {
		var refusal *rpc.Error
		if errors.As(err, &refusal) {
			switch refusal.Code {
			case assistantwire.MemoryEditConflict:
				apierr.WriteCode(w, http.StatusConflict, refusal.Code, i18n.Err("assistant-memory.changed"))
				return
			case assistantwire.MemoryEditInvalid:
				apierr.WriteCode(w, http.StatusBadRequest, refusal.Code, i18n.Err("assistant-memory.invalid"))
				return
			case assistantwire.MemoryMetadataUnavailable:
				apierr.WriteCode(w, http.StatusConflict, refusal.Code, i18n.Err("assistant-memory.unavailable"))
				return
			}
		}
		apierr.Call(w, err)
		return
	}
	apierr.WriteJSON(w, out)
}
