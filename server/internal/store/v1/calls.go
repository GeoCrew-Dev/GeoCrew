package v1

import (
	"context"
	"errors"
	"time"
)

// Calls for help, roll calls and outings (protocol 11.6): messages of the
// lobby that people answer and that someone ends.

// Kinds of calls.
const (
	CallHelp   = "help"
	CallRoll   = "rollcall"
	CallOuting = "outing"
)

// What an answer says: the first three to a call for help, the last to a roll call.
const (
	AnswerSeen   = "seen"
	AnswerComing = "coming"
	AnswerCannot = "cannot"
	AnswerHere   = "here"
)

// Limits of calls.
const (
	// MaxCallDue is how far from now a due time may be, either way.
	MaxCallDue = 7 * 24 * time.Hour
	// CallsKept is how long an ended call stays in Calls.
	CallsKept = 24 * time.Hour
)

// Call is what makes a message one of these.
type Call struct {
	Kind    string
	At      time.Time  // when it was made on the phone, by the server's clock
	Due     *time.Time // answer by, or back by; nil for help
	LateAt  *time.Time // when the team was told that Due had passed
	EndedAt *time.Time
	EndedBy string
	Place   *Place
	Answers []CallAnswer // earliest first
	// Waiting are the members a roll call still waits for; nil for other kinds.
	Waiting []string
}

// Place is where someone was, in WGS84 longitude and latitude.
type Place struct {
	Lon      float64    `json:"lon"`
	Lat      float64    `json:"lat"`
	Accuracy *float64   `json:"accuracy,omitempty"`
	At       *time.Time `json:"at,omitempty"`
}

// CallAnswer is one member's answer, their latest.
type CallAnswer struct {
	Member string
	State  string
	At     time.Time
	Text   string
	Place  *Place
}

// PhoneTime is a moment by the phone's clock, which read Now when it sent
// this; zero times mean now.
type PhoneTime struct{ At, Now time.Time }

// Server is that moment by the server's clock, which reads now (protocol 6.3).
func (p PhoneTime) Server(now time.Time) time.Time {
	now = now.UTC()
	if p.At.IsZero() {
		return now
	}
	at := p.At.UTC()
	if !p.Now.IsZero() {
		at = now.Add(-p.Now.Sub(p.At))
	}
	if at.After(now) {
		return now
	}
	return at
}

// CallInput is a call to make.
type CallInput struct {
	ID, Kind, Text string
	Due            *time.Time
	Place          *Place
	When           PhoneTime
}

// AnswerInput is an answer to a call.
type AnswerInput struct {
	State, Text string
	Place       *Place
	When        PhoneTime
}

// ErrOpenCall refuses deleting a call that has not ended (409 open_call).
var ErrOpenCall = errors.New("the call has not ended")

// LateCall is a call whose due time has passed.
type LateCall struct {
	WorkspaceID string
	Message     Message
}

// Calls is the storage of protocol section 11.6. All of them return the
// message whole; MessageFor makes it what one reader sees.
type Calls interface {
	// StartCall makes a call: a roll call wants start_rollcall, the others no
	// permission at all. The same id again gives the one made before.
	StartCall(ctx context.Context, workspaceID, actor string, in CallInput) (m Message, created bool, err error)
	// MoveCall says where the one calling for help is now, and whether that
	// changed anything: an older place, or one after the end, does not.
	MoveCall(ctx context.Context, workspaceID, actor, id string, p Place, now time.Time) (m Message, changed bool, err error)
	// AnswerCall records actor's answer, and whether it changed anything.
	AnswerCall(ctx context.Context, workspaceID, actor, id string, in AnswerInput) (m Message, changed bool, err error)
	// EndCall ends a call: whoever made it, or the leader.
	EndCall(ctx context.Context, workspaceID, actor, id string, when PhoneTime) (m Message, changed bool, err error)
	// Call is one call; store.ErrNotFound for any other message.
	Call(ctx context.Context, workspaceID, actor, id string) (Message, error)
	// Calls are those not ended, and those ended within CallsKept, newest first.
	Calls(ctx context.Context, workspaceID, actor string) ([]Message, error)
	// LateCalls marks the calls whose due time passed by now without an end,
	// each once ever, and returns them; at most limit.
	LateCalls(ctx context.Context, now time.Time, limit int) ([]LateCall, error)
}
