package api

import (
	"context"
	"errors"
	"net/http"
	"time"

	"github.com/GeoCrew-Dev/GeoCrew/server/internal/perm"
	v1 "github.com/GeoCrew-Dev/GeoCrew/server/internal/store/v1"
)

// Calls for help, roll calls and outings (protocol v1 section 11.6): messages
// of the lobby, told on the realtime channel as any message is (11.7).

const liveCallDue = "call_due"

func (s *Server) v1CallRoutes(mux *http.ServeMux) {
	ws := "/api/v1/workspaces/{ws}"
	mux.Handle("GET "+ws+"/calls", s.v1Auth(s.v1Calls))
	mux.Handle("POST "+ws+"/calls", s.v1Auth(s.v1StartCall))
	mux.Handle("GET "+ws+"/calls/{call}", s.v1Auth(s.v1Call))
	mux.Handle("PUT "+ws+"/calls/{call}/place", s.v1Auth(s.v1MoveCall))
	mux.Handle("PUT "+ws+"/calls/{call}/answer", s.v1Auth(s.v1AnswerCall))
	mux.Handle("POST "+ws+"/calls/{call}/end", s.v1Auth(s.v1EndCall))
}

type v1CallAnswerJSON struct {
	Member string    `json:"member"`
	State  string    `json:"state"`
	At     time.Time `json:"at"`
	Text   string    `json:"text,omitempty"`
	Place  *v1.Place `json:"place,omitempty"`
}

type v1CallJSON struct {
	Kind    string             `json:"kind"`
	At      time.Time          `json:"at"`
	Due     *time.Time         `json:"due"`
	LateAt  *time.Time         `json:"late_at"`
	EndedAt *time.Time         `json:"ended_at"`
	EndedBy *string            `json:"ended_by"`
	Place   *v1.Place          `json:"place"`
	Answers []v1CallAnswerJSON `json:"answers"`
	Waiting *[]string          `json:"waiting,omitempty"`
}

func v1CallOut(c *v1.Call) *v1CallJSON {
	if c == nil {
		return nil
	}
	out := &v1CallJSON{Kind: c.Kind, At: c.At.UTC(), Due: utcTime(c.Due), LateAt: utcTime(c.LateAt), EndedAt: utcTime(c.EndedAt), Place: c.Place, Answers: []v1CallAnswerJSON{}}
	if c.EndedAt != nil {
		by := c.EndedBy
		out.EndedBy = &by
	}
	for _, a := range c.Answers {
		out.Answers = append(out.Answers, v1CallAnswerJSON{a.Member, a.State, a.At.UTC(), a.Text, a.Place})
	}
	if c.Waiting != nil {
		out.Waiting = &c.Waiting
	}
	return out
}

func (s *Server) v1Calls(w http.ResponseWriter, r *http.Request) {
	ws, me := r.PathValue("ws"), v1Who(r).Member.ID
	ms, err := s.V1.Calls(r.Context(), ws, me)
	if err != nil {
		s.v1Fail(w, r, err)
		return
	}
	out := make([]v1MessageJSON, 0, len(ms))
	for _, m := range ms {
		if m, err = s.V1.MessageFor(r.Context(), ws, me, m); err != nil {
			s.v1Fail(w, r, err)
			return
		}
		out = append(out, v1Message(m))
	}
	writeJSON(w, http.StatusOK, map[string]any{"calls": out})
}

func (s *Server) v1Call(w http.ResponseWriter, r *http.Request) {
	m, err := s.V1.Call(r.Context(), r.PathValue("ws"), v1Who(r).Member.ID, r.PathValue("call"))
	s.v1CallAnswered(w, r, m, "", http.StatusOK, err)
}

func (s *Server) v1StartCall(w http.ResponseWriter, r *http.Request) {
	var req struct {
		ID        string     `json:"id"`
		Kind      string     `json:"kind"`
		Text      string     `json:"text"`
		Due       *time.Time `json:"due"`
		Place     *v1.Place  `json:"place"`
		At        time.Time  `json:"at"`
		ClientNow time.Time  `json:"client_now"`
	}
	if !decode(w, r, &req) {
		return
	}
	m, created, err := s.V1.StartCall(r.Context(), r.PathValue("ws"), v1Who(r).Member.ID,
		v1.CallInput{ID: req.ID, Kind: req.Kind, Text: req.Text, Due: req.Due, Place: req.Place, When: v1.PhoneTime{At: req.At, Now: req.ClientNow}})
	switch {
	case err != nil && req.Kind == v1.CallRoll:
		s.v1Refused(w, r, err, perm.StartRollcall)
	case created:
		s.v1CallAnswered(w, r, m, liveMessage, http.StatusCreated, err)
	default:
		s.v1CallAnswered(w, r, m, "", http.StatusOK, err)
	}
}

func (s *Server) v1MoveCall(w http.ResponseWriter, r *http.Request) {
	var req struct {
		Lon       *float64   `json:"lon"`
		Lat       *float64   `json:"lat"`
		Accuracy  *float64   `json:"accuracy"`
		At        *time.Time `json:"at"`
		ClientNow time.Time  `json:"client_now"`
	}
	if !decode(w, r, &req) {
		return
	}
	if req.Lon == nil || req.Lat == nil {
		writeErr(w, http.StatusBadRequest, "invalid", "lon and lat are required")
		return
	}
	m, changed, err := s.V1.MoveCall(r.Context(), r.PathValue("ws"), v1Who(r).Member.ID, r.PathValue("call"),
		v1.Place{Lon: *req.Lon, Lat: *req.Lat, Accuracy: req.Accuracy, At: req.At}, req.ClientNow)
	s.v1CallAnswered(w, r, m, changedCall(changed), http.StatusOK, err)
}

func (s *Server) v1AnswerCall(w http.ResponseWriter, r *http.Request) {
	var req struct {
		State     string    `json:"state"`
		Text      string    `json:"text"`
		Place     *v1.Place `json:"place"`
		At        time.Time `json:"at"`
		ClientNow time.Time `json:"client_now"`
	}
	if !decode(w, r, &req) {
		return
	}
	m, changed, err := s.V1.AnswerCall(r.Context(), r.PathValue("ws"), v1Who(r).Member.ID, r.PathValue("call"),
		v1.AnswerInput{State: req.State, Text: req.Text, Place: req.Place, When: v1.PhoneTime{At: req.At, Now: req.ClientNow}})
	s.v1CallAnswered(w, r, m, changedCall(changed), http.StatusOK, err)
}

func (s *Server) v1EndCall(w http.ResponseWriter, r *http.Request) {
	var req struct {
		At        time.Time `json:"at"`
		ClientNow time.Time `json:"client_now"`
	}
	if !decode(w, r, &req) {
		return
	}
	m, changed, err := s.V1.EndCall(r.Context(), r.PathValue("ws"), v1Who(r).Member.ID, r.PathValue("call"), v1.PhoneTime{At: req.At, Now: req.ClientNow})
	s.v1CallAnswered(w, r, m, changedCall(changed), http.StatusOK, err)
}

// changedCall is how a change of a call is told; "" when there was none.
func changedCall(changed bool) string {
	if changed {
		return liveMessageChanged
	}
	return ""
}

// v1CallAnswered answers with call m as the caller sees it, telling the team
// on the realtime channel with a message of type live when that is not "".
func (s *Server) v1CallAnswered(w http.ResponseWriter, r *http.Request, m v1.Message, live string, status int, err error) {
	if err != nil {
		s.v1ChatFail(w, r, err, "")
		return
	}
	ws := r.PathValue("ws")
	if live != "" {
		s.v1LiveMessage(ws, live, m)
	}
	if m, err = s.V1.MessageFor(r.Context(), ws, v1Who(r).Member.ID, m); err != nil {
		s.v1Fail(w, r, err)
		return
	}
	writeJSON(w, status, v1Message(m))
}

// WatchCalls looks every so often for roll calls whose time is up and people
// out past the time they said, and tells the team of each once: a member
// whose phone has died is still missed (protocol 11.6). Runs until ctx ends.
func (s *Server) WatchCalls(ctx context.Context, every time.Duration) {
	t := time.NewTicker(every)
	defer t.Stop()
	for {
		s.tellLateCalls(ctx, time.Now())
		select {
		case <-ctx.Done():
			return
		case <-t.C:
		}
	}
}

// tellLateCalls tells of the calls whose time has passed by now, and returns how many.
func (s *Server) tellLateCalls(ctx context.Context, now time.Time) int {
	late, err := s.V1.LateCalls(ctx, now, 100)
	if err != nil && !errors.Is(err, context.Canceled) {
		s.logger().Warn("late calls", "err", err)
	}
	for _, l := range late {
		s.v1LiveMessage(l.WorkspaceID, liveCallDue, l.Message)
	}
	return len(late)
}
