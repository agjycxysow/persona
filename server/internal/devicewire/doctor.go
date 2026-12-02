package devicewire

// DoctorStatus is a DoctorCheck outcome: ok, warn or fail.
type DoctorStatus string

const (
	DoctorStatusOK   DoctorStatus = "ok"
	DoctorStatusWarn DoctorStatus = "warn"
	DoctorStatusFail DoctorStatus = "fail"
)

// Valid reports whether s is a defined DoctorStatus value.
func (s DoctorStatus) Valid() bool {
	return s == DoctorStatusOK || s == DoctorStatusWarn || s == DoctorStatusFail
}

// DoctorState is a DoctorCheck generated-file state: empty (non-file check), current, stale, missing or unanswered.
type DoctorState string

const (
	DoctorStateNone       DoctorState = ""
	DoctorStateCurrent    DoctorState = "current"
	DoctorStateStale      DoctorState = "stale"
	DoctorStateMissing    DoctorState = "missing"
	DoctorStateUnanswered DoctorState = "unanswered"
)

// Valid reports whether s is a defined DoctorState value.
func (s DoctorState) Valid() bool {
	switch s {
	case DoctorStateNone, DoctorStateCurrent, DoctorStateStale, DoctorStateMissing, DoctorStateUnanswered:
		return true
	default:
		return false
	}
}

// DoctorCheck is one line of a machine's node.doctor / node.doctor.fix report (same wire shape as node.DoctorCheck).
type DoctorCheck struct {
	Name   string       `json:"name"`
	Status DoctorStatus `json:"status"`
	State  DoctorState  `json:"state"`
	Detail string       `json:"detail"`
	Hint   string       `json:"hint"`
	Items  []string     `json:"items"`
}
