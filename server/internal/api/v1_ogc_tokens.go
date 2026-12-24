package api

import (
	"errors"
	"net/http"
	"strings"
	"time"

	"github.com/GeoCrew-Dev/GeoCrew/server/internal/perm"
	"github.com/GeoCrew-Dev/GeoCrew/server/internal/store"
	v1 "github.com/GeoCrew-Dev/GeoCrew/server/internal/store/v1"
)

// Read-only tokens for desktop GIS (protocol v1 17.1). What they read is in
// v1_ogc.go.

func (s *Server) v1OGCTokenRoutes(mux *http.ServeMux) {
	ws := "/api/v1/workspaces/{ws}/ogc-tokens"
	mux.Handle("GET "+ws, s.v1Auth(s.v1OGCTokens))
	mux.Handle("POST "+ws, s.v1Auth(s.v1CreateOGCToken))
	mux.Handle("DELETE "+ws+"/{token}", s.v1Auth(s.v1RevokeOGCToken))
}

type v1OGCTokenJSON struct {
	ID         string     `json:"id"`
	Name       string     `json:"name"`
	Member     string     `json:"member"`
	CreatedAt  time.Time  `json:"created_at"`
	LastUsedAt *time.Time `json:"last_used_at"`
	Token      string     `json:"token,omitempty"`
}

func v1OGCToken(t v1.OGCToken, token string) v1OGCTokenJSON {
	var groups []string
	for ; len(token) > 5; token = token[5:] {
		groups = append(groups, token[:5])
	}
	return v1OGCTokenJSON{t.ID, t.Name, t.Member, t.CreatedAt.UTC(), utcTime(t.LastUsedAt), strings.Join(append(groups, token), "-")}
}

func (s *Server) v1OGCTokens(w http.ResponseWriter, r *http.Request) {
	tokens, err := s.V1.OGCTokens(r.Context(), r.PathValue("ws"), v1Who(r).Member.ID)
	if err != nil {
		s.v1Fail(w, r, err)
		return
	}
	out := make([]v1OGCTokenJSON, len(tokens))
	for i, t := range tokens {
		out[i] = v1OGCToken(t, "")
	}
	// What none of them reads, for the page where they are made to say so.
	unread := []string{}
	layers, err := s.V1.OGCLayers(r.Context(), r.PathValue("ws"), v1Who(r).Member.ID)
	if err != nil && !errors.Is(err, store.ErrForbidden) {
		s.v1Fail(w, r, err)
		return
	}
	for _, l := range layers {
		if len(ogcSystems(l)) == 0 {
			unread = append(unread, l.ID)
		}
	}
	writeJSON(w, http.StatusOK, map[string]any{"tokens": out, "unread": unread})
}

func (s *Server) v1CreateOGCToken(w http.ResponseWriter, r *http.Request) {
	var req struct {
		Name string `json:"name"`
	}
	if !decode(w, r, &req) {
		return
	}
	name, ok := v1Text(req.Name)
	if !ok {
		writeErr(w, http.StatusBadRequest, "invalid", "name is 1 to 64 characters")
		return
	}
	made, token, err := s.V1.CreateOGCToken(r.Context(), r.PathValue("ws"), v1Who(r).Member.ID, name)
	if errors.Is(err, v1.ErrTooMany) {
		writeErr(w, http.StatusConflict, "too_many", "there are 20 tokens already: end one you no longer use")
		return
	}
	if err != nil {
		s.v1Refused(w, r, err, perm.ExportData)
		return
	}
	writeJSON(w, http.StatusCreated, v1OGCToken(made, token))
}

func (s *Server) v1RevokeOGCToken(w http.ResponseWriter, r *http.Request) {
	if err := s.V1.RevokeOGCToken(r.Context(), r.PathValue("ws"), v1Who(r).Member.ID, r.PathValue("token")); err != nil {
		s.v1Fail(w, r, err)
		return
	}
	w.WriteHeader(http.StatusNoContent)
}
