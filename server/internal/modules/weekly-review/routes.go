package weeklyreview

import (
	"encoding/json"
	"errors"
	"io"
	"net/http"

	"github.com/nwverse/persona/server/internal/apierr"
	"github.com/nwverse/persona/server/internal/assistantwire"
	"github.com/nwverse/persona/server/internal/i18n"
)

// settingsBodyMax bounds a settings body.
const settingsBodyMax = 8 << 10

// GET /api/v1/weekly-reviews: the kept reviews, newest first (WeeklyReviewList).
func (s *service) listRoute(w http.ResponseWriter, r *http.Request) {
	if s.port == nil {
		unavailable(w)
		return
	}
	idx, err := s.records().list(r.Context())
	if err != nil {
		s.logf("list: %v", err)
		unavailable(w)
		return
	}
	apierr.WriteJSON(w, idx)
}

// GET /api/v1/weekly-reviews/{id}: one review (WeeklyReview); 404 for an id that is none.
func (s *service) getRoute(w http.ResponseWriter, r *http.Request) {
	if s.port == nil {
		unavailable(w)
		return
	}
	id := assistantwire.WeeklyReviewID(r.PathValue("id"))
	if !idPattern.MatchString(string(id)) {
		apierr.Write(w, http.StatusNotFound, i18n.Err("http-status.not_found"))
		return
	}
	review, found, err := s.records().review(r.Context(), id)
	if err != nil {
		s.logf("read %s: %v", id, err)
		unavailable(w)
		return
	}
	if !found {
		apierr.Write(w, http.StatusNotFound, i18n.Err("http-status.not_found"))
		return
	}
	apierr.WriteJSON(w, review)
}

// POST /api/v1/weekly-reviews: prepare the review of the last seven days now. It answers 202 at once with the review
// as preparing (the same one when this week's is already being prepared); the pages follow in the background.
func (s *service) startRoute(w http.ResponseWriter, r *http.Request) {
	if !fullRole(w, r) {
		return
	}
	review, err := s.begin(r.Context(), s.now())
	if err != nil {
		s.logf("begin: %v", err)
		unavailable(w)
		return
	}
	w.Header().Set("Content-Type", "application/json; charset=utf-8")
	w.WriteHeader(http.StatusAccepted)
	_ = json.NewEncoder(w).Encode(review)
}

// GET /api/v1/weekly-review/settings: the settings in force (WeeklyReviewSettings).
func (s *service) settingsRoute(w http.ResponseWriter, r *http.Request) {
	if s.port == nil {
		unavailable(w)
		return
	}
	apierr.WriteJSON(w, settingsOf(s.port.Setting(r.Context())))
}

// PUT /api/v1/weekly-review/settings: the owner's own change from a client, the whole object (400 for anything else);
// it answers the settings now in force.
func (s *service) putSettingsRoute(w http.ResponseWriter, r *http.Request) {
	if !fullRole(w, r) {
		return
	}
	if s.port == nil {
		unavailable(w)
		return
	}
	body, err := io.ReadAll(http.MaxBytesReader(w, r.Body, settingsBodyMax))
	if err != nil {
		apierr.Write(w, http.StatusRequestEntityTooLarge, i18n.Err("http-status.too_large"))
		return
	}
	next, err := settingCheck(body)
	if err != nil || next == nil {
		if err == nil {
			err = errors.New("the settings must be an object")
		}
		apierr.Write(w, http.StatusBadRequest, err)
		return
	}
	if err := s.port.PutSetting(r.Context(), next); err != nil {
		s.logf("save the settings: %v", err)
		unavailable(w)
		return
	}
	apierr.WriteJSON(w, settingsOf(next))
}

// fullRole refuses a read-only device's write.
func fullRole(w http.ResponseWriter, r *http.Request) bool {
	if role := r.Header.Get(assistantwire.RoleHeader); role != "" && role != "full" {
		apierr.Write(w, http.StatusForbidden, i18n.Err("http-status.forbidden"))
		return false
	}
	return true
}

func unavailable(w http.ResponseWriter) {
	apierr.Write(w, http.StatusServiceUnavailable, i18n.Err("http-status.unavailable"))
}
