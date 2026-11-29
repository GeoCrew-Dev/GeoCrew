package api

import (
	"context"
	"encoding/json"
	"errors"
	"net/http"
	"strconv"
	"time"

	"github.com/GeoCrew-Dev/GeoCrew/server/internal/store"
	v1 "github.com/GeoCrew-Dev/GeoCrew/server/internal/store/v1"
)

// The leader's record of what members ask the team's model (protocol v1 13.3,
// ADR 0011): off unless the leader turns it on, the team told when it is,
// kept for its days, all deleted when it is turned off.

func (s *Server) v1SetAILogging(w http.ResponseWriter, r *http.Request) {
	var req struct {
		Enabled bool `json:"enabled"`
		Days    int  `json:"days"`
	}
	if !decode(w, r, &req) {
		return
	}
	ws := r.PathValue("ws")
	_, changed, err := s.V1.SetAILogging(r.Context(), ws, v1Who(r).Member.ID, req.Enabled, req.Days)
	if errors.Is(err, store.ErrForbidden) {
		writeErr(w, http.StatusForbidden, "forbidden", "only the leader keeps a record of what members ask")
		return
	}
	if err != nil {
		s.v1Fail(w, r, err)
		return
	}
	if changed {
		b, _ := json.Marshal(map[string]string{"type": liveAIChanged})
		s.Live.Broadcast(ws, b)
	}
	s.v1GetAI(w, r)
}

type aiLogEntry struct {
	ID      string          `json:"id"`
	Member  string          `json:"member"`
	At      time.Time       `json:"at"`
	Request json.RawMessage `json:"request"`
	Reply   json.RawMessage `json:"reply"`
}

func (s *Server) v1AILogs(w http.ResponseWriter, r *http.Request) {
	ctx, wsID := r.Context(), r.PathValue("ws")
	ws, err := s.V1.Workspace(ctx, wsID)
	if err != nil {
		s.v1Fail(w, r, err)
		return
	}
	// The leader alone; no one else reads anyone's, their own neither (protocol 13.3).
	if v1Who(r).Member.ID != ws.Leader {
		writeErr(w, http.StatusForbidden, "forbidden", "only the leader reads the record")
		return
	}
	q := r.URL.Query()
	limit := v1.DefaultAILogPage
	if l := q.Get("limit"); l != "" {
		if limit, err = strconv.Atoi(l); err != nil || limit < 1 || limit > v1.MaxAILogPage {
			writeErr(w, http.StatusBadRequest, "invalid", "limit is 1 to 200")
			return
		}
	}
	logs, err := s.V1.AILogs(ctx, wsID, q.Get("member"), q.Get("before"), limit)
	if err != nil {
		s.v1Fail(w, r, err)
		return
	}
	out := make([]aiLogEntry, 0, len(logs))
	for _, e := range logs {
		out = append(out, aiLogEntry{e.ID, e.Member, e.At, e.Request, e.Reply})
	}
	writeJSON(w, http.StatusOK, out)
}

// aiLogRequest is what the record keeps of a request: the messages and the
// names of the tools offered, not the tools' whole descriptions.
func aiLogRequest(in map[string]json.RawMessage) []byte {
	var tools []struct {
		Function struct {
			Name string `json:"name"`
		} `json:"function"`
	}
	names := []string{}
	if json.Unmarshal(in["tools"], &tools) == nil {
		for _, t := range tools {
			if t.Function.Name != "" {
				names = append(names, t.Function.Name)
			}
		}
	}
	b, _ := json.Marshal(map[string]any{"messages": in["messages"], "tools": names})
	return b
}

// PruneAILogs deletes what records have kept past their days, every [every] until ctx ends.
func (s *Server) PruneAILogs(ctx context.Context, every time.Duration) {
	t := time.NewTicker(every)
	defer t.Stop()
	for {
		if _, err := s.V1.PruneAILogs(ctx, time.Now()); err != nil && ctx.Err() == nil {
			s.Log.Error("pruning the AI record", "err", err)
		}
		select {
		case <-ctx.Done():
			return
		case <-t.C:
		}
	}
}
