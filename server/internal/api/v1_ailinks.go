package api

import (
	"errors"
	"net/http"
	"time"

	"github.com/GeoCrew-Dev/GeoCrew/server/internal/perm"
	"github.com/GeoCrew-Dev/GeoCrew/server/internal/store"
	v1 "github.com/GeoCrew-Dev/GeoCrew/server/internal/store/v1"
)

// AI links (protocol v1 18.1, 18.2): making, listing and ending them, and the
// leader's switch for writing.

func (s *Server) v1AILinkRoutes(mux *http.ServeMux) {
	ws := "/api/v1/workspaces/{ws}"
	mux.Handle("GET "+ws+"/ai-links", s.v1Auth(s.v1AILinks))
	mux.Handle("POST "+ws+"/ai-links", s.v1Auth(s.v1CreateAILink))
	mux.Handle("DELETE "+ws+"/ai-links/{link}", s.v1Auth(s.v1DeleteAILink))
	mux.Handle("PUT "+ws+"/ai-links/write", s.v1Auth(s.v1SetAIWrite))
}

type v1AILinkJSON struct {
	ID         string     `json:"id"`
	Member     string     `json:"member"`
	Name       string     `json:"name"`
	Write      bool       `json:"write"`
	CreatedAt  time.Time  `json:"created_at"`
	ExpiresAt  time.Time  `json:"expires_at"`
	LastUsedAt *time.Time `json:"last_used_at"`
}

func v1AILinkOut(l v1.AILink) v1AILinkJSON {
	return v1AILinkJSON{l.ID, l.Member, l.Name, l.Write, l.CreatedAt.UTC(), l.ExpiresAt.UTC(), utcTime(l.LastUsedAt)}
}

func (s *Server) v1AILinks(w http.ResponseWriter, r *http.Request) {
	write, links, err := s.V1.AILinks(r.Context(), r.PathValue("ws"), v1Who(r).Member.ID)
	if err != nil {
		s.v1Fail(w, r, err)
		return
	}
	out := make([]v1AILinkJSON, 0, len(links))
	for _, l := range links {
		out = append(out, v1AILinkOut(l))
	}
	writeJSON(w, http.StatusOK, map[string]any{"write": write, "links": out})
}

func (s *Server) v1CreateAILink(w http.ResponseWriter, r *http.Request) {
	var req struct {
		Name  string `json:"name"`
		Days  *int   `json:"days"`
		Write bool   `json:"write"`
	}
	if !decode(w, r, &req) {
		return
	}
	days := v1.DefaultAILinkDays
	if req.Days != nil {
		// 0 is not "as usual" when someone writes it.
		if days = *req.Days; days == 0 {
			days = -1
		}
	}
	ws := r.PathValue("ws")
	l, token, err := s.V1.CreateAILink(r.Context(), ws, v1Who(r).Member.ID, req.Name, days, req.Write)
	switch {
	case errors.Is(err, v1.ErrAIWriteOff):
		writeErr(w, http.StatusConflict, "ai_write_off", "the leader has not turned writing by AI tools on")
	case errors.Is(err, store.ErrInvalid):
		writeErr(w, http.StatusBadRequest, "invalid", "name is 1 to 64 characters, days 1 to 30, and each member has 10 links at most")
	case err != nil:
		s.v1Refused(w, r, err, perm.CreateAILinks)
	default:
		writeJSON(w, http.StatusCreated, map[string]any{"link": v1AILinkOut(l), "token": token, "path": "/api/v1/workspaces/" + ws + "/mcp"})
	}
}

func (s *Server) v1DeleteAILink(w http.ResponseWriter, r *http.Request) {
	if err := s.V1.DeleteAILink(r.Context(), r.PathValue("ws"), v1Who(r).Member.ID, r.PathValue("link")); err != nil {
		s.v1Fail(w, r, err)
		return
	}
	w.WriteHeader(http.StatusNoContent)
}

func (s *Server) v1SetAIWrite(w http.ResponseWriter, r *http.Request) {
	var req struct {
		On *bool `json:"on"`
	}
	if !decode(w, r, &req) {
		return
	}
	if req.On == nil {
		writeErr(w, http.StatusBadRequest, "invalid", "on is required")
		return
	}
	if err := s.V1.SetAIWrite(r.Context(), r.PathValue("ws"), v1Who(r).Member.ID, *req.On); err != nil {
		s.v1Fail(w, r, err)
		return
	}
	s.v1AILinks(w, r)
}
