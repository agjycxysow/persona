package personaltodos

import (
	"cmp"
	"context"
	"encoding/json"
	"errors"
	"io"
	"net/http"
	"slices"

	"github.com/nwverse/persona/server/internal/modapi"
)

type service struct {
	port modapi.PersonalTodoPort
	logf func(string, ...any)
}

type createItemRequest struct {
	modapi.PersonalTodoPlan
	Title string `json:"title"`
	Notes string `json:"notes"`
}

type itemResponse struct {
	Item modapi.PersonalTodo `json:"item"`
}

type listResponse struct {
	Items []modapi.PersonalTodo `json:"items"`
}

func (s service) ownerRoute(next http.HandlerFunc) http.HandlerFunc {
	return func(w http.ResponseWriter, r *http.Request) {
		if !modapi.FullDeviceRequest(r) {
			http.Error(w, http.StatusText(http.StatusForbidden), http.StatusForbidden)
			return
		}
		if s.port == nil {
			http.Error(w, http.StatusText(http.StatusServiceUnavailable), http.StatusServiceUnavailable)
			return
		}
		next(w, r)
	}
}

func (s service) list(w http.ResponseWriter, r *http.Request) {
	result, err := s.listItems(r.Context())
	if err != nil {
		s.fail(w, err)
		return
	}
	writeJSON(w, http.StatusOK, result)
}

func (s service) listItems(ctx context.Context) (listResponse, error) {
	items, err := s.port.List(ctx)
	if err != nil {
		return listResponse{}, err
	}
	items = slices.DeleteFunc(items, func(item modapi.PersonalTodo) bool { return item.ScheduleOnly })
	slices.SortFunc(items, func(a, b modapi.PersonalTodo) int {
		if byTime := b.CreatedAt.Compare(a.CreatedAt); byTime != 0 {
			return byTime
		}
		return cmp.Compare(a.ID, b.ID)
	})
	return listResponse{Items: items}, nil
}

func itemID(r *http.Request) modapi.PersonalTodoID { return modapi.PersonalTodoID(r.PathValue("id")) }

func (s service) get(w http.ResponseWriter, r *http.Request) {
	item, err := s.port.Get(r.Context(), itemID(r))
	s.answerItem(w, http.StatusOK, item, err)
}

func (s service) create(w http.ResponseWriter, r *http.Request) {
	var in createItemRequest
	if err := decodeBody(w, r, &in); err != nil {
		writeDecodeError(w, err)
		return
	}
	item, err := s.port.Create(r.Context(), in.Title, in.Notes, in.PersonalTodoPlan)
	s.answerItem(w, http.StatusCreated, item, err)
}

func (s service) edit(w http.ResponseWriter, r *http.Request) {
	var in modapi.PersonalTodoEdit
	if err := decodeBody(w, r, &in); err != nil {
		writeDecodeError(w, err)
		return
	}
	item, err := s.port.Edit(r.Context(), itemID(r), in)
	s.answerItem(w, http.StatusOK, item, err)
}

func (s service) delegate(w http.ResponseWriter, r *http.Request) {
	result, err := s.port.Delegate(r.Context(), itemID(r))
	if err != nil {
		s.fail(w, err)
		return
	}
	writeJSON(w, http.StatusOK, result)
}

func (s service) delete(w http.ResponseWriter, r *http.Request) {
	if err := s.port.Delete(r.Context(), itemID(r)); err != nil {
		s.fail(w, err)
		return
	}
	w.WriteHeader(http.StatusNoContent)
}

func (s service) someday(w http.ResponseWriter, r *http.Request) {
	var in struct {
		Until modapi.PersonalTodoTime `json:"until"`
	}
	if err := decodeBody(w, r, &in); err != nil && !errors.Is(err, io.EOF) {
		writeDecodeError(w, err)
		return
	}
	item, err := s.port.Someday(r.Context(), itemID(r), in.Until)
	s.answerItem(w, http.StatusOK, item, err)
}

func (s service) clearSomeday(w http.ResponseWriter, r *http.Request) {
	item, err := s.port.ClearSomeday(r.Context(), itemID(r))
	s.answerItem(w, http.StatusOK, item, err)
}

func (s service) restore(w http.ResponseWriter, r *http.Request) {
	item, err := s.port.Restore(r.Context(), itemID(r))
	s.answerItem(w, http.StatusOK, item, err)
}

func (s service) importReminders(w http.ResponseWriter, r *http.Request) {
	var in struct {
		Items []modapi.ImportedReminder `json:"items"`
	}
	if err := decodeBody(w, r, &in); err != nil {
		writeDecodeError(w, err)
		return
	}
	res, err := s.port.ImportReminders(r.Context(), in.Items)
	if err != nil {
		s.fail(w, err)
		return
	}
	writeJSON(w, http.StatusOK, res)
}

func (s service) answerItem(w http.ResponseWriter, status int, item modapi.PersonalTodo, err error) {
	if err != nil {
		s.fail(w, err)
		return
	}
	writeJSON(w, status, itemResponse{Item: item})
}

func (s service) fail(w http.ResponseWriter, err error) {
	status := http.StatusInternalServerError
	switch {
	case errors.Is(err, modapi.ErrPersonalTodoNotFound):
		status = http.StatusNotFound
	case errors.Is(err, modapi.ErrPersonalTodoInvalid):
		status = http.StatusBadRequest
	case errors.Is(err, modapi.ErrPersonalTodoConflict):
		status = http.StatusConflict
	case errors.Is(err, modapi.ErrPersonalTodoUnavailable):
		status = http.StatusServiceUnavailable
	}
	if status >= http.StatusInternalServerError {
		s.logf("personal to-dos request: %v", err)
	}
	http.Error(w, http.StatusText(status), status)
}

func decodeBody(w http.ResponseWriter, r *http.Request, out any) error {
	dec := json.NewDecoder(http.MaxBytesReader(w, r.Body, 4<<20))
	dec.DisallowUnknownFields()
	if err := dec.Decode(out); err != nil {
		return err
	}
	if err := dec.Decode(new(json.RawMessage)); err != io.EOF {
		if err != nil {
			return err
		}
		return modapi.ErrPersonalTodoInvalid
	}
	return nil
}

func writeDecodeError(w http.ResponseWriter, err error) {
	status := http.StatusBadRequest
	if _, ok := errors.AsType[*http.MaxBytesError](err); ok {
		status = http.StatusRequestEntityTooLarge
	}
	http.Error(w, http.StatusText(status), status)
}

func writeJSON(w http.ResponseWriter, status int, out any) {
	w.Header().Set("Content-Type", "application/json; charset=utf-8")
	w.WriteHeader(status)
	_ = json.NewEncoder(w).Encode(out)
}
