package executionpools

import (
	"context"
	"crypto/rand"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"net/http"
	"strconv"
	"strings"
	"sync"
	"time"

	"github.com/nwverse/persona/server/internal/apierr"
	"github.com/nwverse/persona/server/internal/assistantwire"
	"github.com/nwverse/persona/server/internal/i18n"
	"github.com/nwverse/persona/server/internal/proto"
	"github.com/nwverse/persona/server/internal/rpc"
)

// The core's types the module names, structurally identical to internal/execpoolhost's aliases.
type (
	settingsStore = interface {
		Setting(ctx context.Context, key string, out any) (bool, error)
		PutSetting(ctx context.Context, key string, v any) error
	}
	execVerdict = interface {
		Spec() proto.ExecutionSpec
		Launcher() string
		WireModel() string
		Blocked() bool
		Level() proto.CombinationLevel
		Rank() int
		Err() error
		Format(lang i18n.Lang) proto.CombinationVerdict
	}
	execDecl = interface {
		Alias(name string) (proto.ExecutionSpec, bool)
		HasRuntime(runtime string) bool
		CheckChannelModel(channel, model string) (displayName string, channelKnown, modelOffered bool)
		Resolve(spec proto.ExecutionSpec, machine string) execVerdict
		MachineIDs() []string
		MachineOnline(id string) bool
		LaunchersForChannel(channel string) []string
	}
)

// Host is what the module asks of the core (internal/execpoolhost.Host, the same methods).
type Host interface {
	Logf(format string, args ...any)
	Settings() settingsStore
	Setting(ctx context.Context, key string, out any) (bool, error)
	PutSettings(ctx context.Context, values map[string]any) error
	ExecDecl(ctx context.Context) execDecl
	DeviceIDs(ctx context.Context) []string
	MachineIDByName(ctx context.Context, name string) (string, bool)
	Sessions(ctx context.Context, machineID string) ([]proto.Session, error)
	HeadroomChecker(ctx context.Context) func(machine, launcher, model string, now time.Time) (known bool, h float64, percent float64)
	GroupClaims(group string) int
	TryClaimGroup(group string, active, cap int) (release func(), inFlight int, ok bool)
	RequestLang(r *http.Request) i18n.Lang
	AppLang(ctx context.Context, lang string) i18n.Lang
}

// Service is the module's layer on one manager (internal/execpoolhost.Layer).
type Service struct {
	h    Host
	mu   sync.Mutex
	book execPoolBook

	resMu          sync.Mutex
	reservations   map[assistantwire.ExecutionPoolReservationID]*poolReservation
	reservationTTL time.Duration
}

// New makes the module's layer on h.
func New(h Host) *Service {
	return &Service{
		h:              h,
		reservationTTL: defaultPoolReservationTTL,
	}
}

func (s *Service) logf(format string, args ...any) {
	if s.h != nil {
		s.h.Logf(format, args...)
	}
}

func fullRole(r *http.Request) bool {
	role := r.Header.Get(assistantwire.RoleHeader)
	return role == "" || role == "full"
}

func decodeBody(w http.ResponseWriter, r *http.Request, v any, limit int64) error {
	return json.NewDecoder(http.MaxBytesReader(w, r.Body, limit)).Decode(v)
}

func writeBodyErr(w http.ResponseWriter, err, bad error) {
	var tooLarge *http.MaxBytesError
	if errors.As(err, &tooLarge) {
		apierr.WriteCode(w, http.StatusRequestEntityTooLarge, proto.CodeTooLarge, fmt.Errorf("request body is larger than %d bytes", tooLarge.Limit))
		return
	}
	apierr.Write(w, http.StatusBadRequest, bad)
}

func queryRevision(r *http.Request) (*int64, bool) {
	q := strings.TrimSpace(r.URL.Query().Get("revision"))
	if q == "" {
		return nil, true
	}
	n, err := strconv.ParseInt(q, 10, 64)
	if err != nil || n < 0 {
		return nil, false
	}
	return &n, true
}

func badRequest(err error, lang i18n.Lang) error {
	return &rpc.Error{Code: assistantwire.CodeBadRequest, Message: i18n.Localize(err, lang)}
}

func randomHex(n int) string {
	b := make([]byte, n)
	_, _ = rand.Read(b)
	return hex.EncodeToString(b)
}
