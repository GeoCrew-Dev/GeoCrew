// Package api implements the GeoCrew protocol v0 over HTTP and WebSocket.
package api

import (
	"context"
	"encoding/json"
	"errors"
	"github.com/GeoCrew-Dev/GeoCrew/server/internal/metrics"
	"log/slog"
	"net"
	"net/http"
	"strings"
	"sync"
	"time"

	"github.com/GeoCrew-Dev/GeoCrew/server/internal/blob"
	"github.com/GeoCrew-Dev/GeoCrew/server/internal/push"
	"github.com/GeoCrew-Dev/GeoCrew/server/internal/realtime"
	"github.com/GeoCrew-Dev/GeoCrew/server/internal/store"
	v1 "github.com/GeoCrew-Dev/GeoCrew/server/internal/store/v1"
)

// ProtocolVersion is the GeoCrew sync protocol version this server speaks.
const ProtocolVersion = "0"

// Capabilities advertised by /info so clients can adapt to older servers.
var Capabilities = []string{"sync", "files", "realtime", "roles", "history", "settings", "export", "comments", "package", "alerts", "view", "samples", "sections", "kml", "routes", "checks", "rollcall", "gpkg", "outing", "boreholes", "structures", "workload", "gpx", "archive", "mcp", "mcp_write"}

// Server wires the store, file storage and realtime hub into HTTP handlers.
type Server struct {
	Name    string
	Version string
	Store   store.Store
	Files   *blob.Disk
	Hub     *realtime.Hub
	// Live is protocol v1's realtime channel (section 10).
	Live *realtime.V1Hub
	Log  *slog.Logger
	// Push delivers notices to registered device endpoints; nil disables
	// push (the "push" capability is then not advertised).
	Push *push.Sender

	// V1 serves protocol v1 next to v0 (M3); nil leaves the v1 routes out.
	V1 v1.Store
	// ogcCache keeps where each layer lies, for desktop GIS.
	ogcCache ogcBoundsCache
	// Fingerprint is the SHA-256 of the TLS certificate's public key that
	// phones pin (protocol v1 3.4); empty when the server speaks plain HTTP.
	Fingerprint string

	// The review seq each workspace was last told of (protocol v1 15.4).
	reviewsTold sync.Map

	// MaxPushFeatures bounds one push request.
	MaxPushFeatures int
	// MaxPullFeatures bounds one pull page.
	MaxPullFeatures int
	// MaxFileSize bounds an attachment of protocol v1, in bytes (max_file_size); v1.MaxFileSize when 0.
	MaxFileSize int64
	// DisableCreate rejects new workspaces, e.g. once a team is set up.
	DisableCreate bool
	// TrustProxy keys rate limits on X-Forwarded-For (set behind a reverse proxy).
	TrustProxy bool
	// JoinPerMinute limits create and join attempts per client address (default 10).
	JoinPerMinute int
	// Metrics, when set, counts requests by route pattern; see MetricsHandler.
	Metrics *metrics.Registry
	// AIAllowPrivate lets the team's model service be on this machine or a
	// private network, over http too (protocol 13.4): a model on the team's
	// own network. Off, only https to public addresses.
	AIAllowPrivate bool
	// AIClient, when set, asks the model services instead of the guarded
	// client (tests).
	AIClient *http.Client
	aiOnce   sync.Once
	aiHTTP   *http.Client

	// LANOnly refuses requests from addresses outside the local network: a
	// leader's phone serving its hotspot is not to be found from the mobile
	// network it is also on (ADR 0021).
	LANOnly bool

	// web keeps browsers' pending logins (protocol v1 12.1).
	web *webLogins
}

const maxJSONBody = 16 << 20

func (s *Server) logger() *slog.Logger {
	if s.Log != nil {
		return s.Log
	}
	return slog.Default()
}

// Handler returns the full HTTP handler.
func (s *Server) Handler() http.Handler {
	if s.MaxPushFeatures == 0 {
		s.MaxPushFeatures = 500
	}
	if s.MaxPullFeatures == 0 {
		s.MaxPullFeatures = 500
	}
	if s.MaxFileSize == 0 {
		s.MaxFileSize = v1.MaxFileSize
	}
	if s.Hub == nil {
		s.Hub = realtime.NewHub()
	}
	if s.Live == nil {
		s.Live = realtime.NewV1Hub()
	}
	mux := http.NewServeMux()
	mux.HandleFunc("GET /healthz", func(w http.ResponseWriter, r *http.Request) { w.Write([]byte("ok\n")) })
	mux.HandleFunc("GET /api/v0/info", s.info)
	if s.JoinPerMinute == 0 {
		s.JoinPerMinute = 10
	}
	joins := newLimiter(s.JoinPerMinute, s.JoinPerMinute)
	mux.HandleFunc("POST /api/v0/workspaces", s.limited(joins, s.createWorkspace))
	mux.HandleFunc("POST /api/v0/workspaces/join", s.limited(joins, s.join))
	if s.V1 != nil {
		s.v1Routes(mux, joins)
	}

	ws := "/api/v0/workspaces/{ws}"
	mux.Handle("GET "+ws, s.view(s.workspace))
	mux.Handle("PATCH "+ws, s.auth(s.updateWorkspace, leaderOnly))
	mux.Handle("GET "+ws+"/members", s.view(s.members))
	mux.Handle("PATCH "+ws+"/members/{member}", s.auth(s.setRole, leaderOnly))
	mux.Handle("DELETE "+ws+"/members/{member}", s.auth(s.revoke, leaderOnly))
	mux.Handle("POST "+ws+"/invite", s.auth(s.resetInvite, leaderOnly))
	mux.Handle("GET "+ws+"/settings", s.view(s.settings))
	mux.Handle("PUT "+ws+"/settings", s.auth(s.open(s.putSettings), leaderOnly))
	mux.Handle("GET "+ws+"/features", s.view(s.pull))
	mux.Handle("POST "+ws+"/features", s.auth(s.open(s.push), writers))
	mux.Handle("GET "+ws+"/features/{feature}/history", s.view(s.history))
	mux.Handle("GET "+ws+"/export.geojson", s.view(s.exportGeoJSON))
	mux.Handle("GET "+ws+"/export.samples.csv", s.view(s.exportSamples))
	mux.Handle("GET "+ws+"/export.sections.csv", s.view(s.exportSections))
	mux.Handle("GET "+ws+"/export.boreholes.csv", s.view(s.exportBoreholes))
	mux.Handle("GET "+ws+"/export.structures.csv", s.view(s.exportStructures))
	mux.Handle("GET "+ws+"/export.workload.csv", s.view(s.exportWorkload))
	mux.Handle("GET "+ws+"/export.routes.csv", s.view(s.exportRoutes))
	mux.Handle("GET "+ws+"/export.kml", s.view(s.exportKML))
	mux.Handle("GET "+ws+"/export.gpx", s.view(s.exportGPX))
	mux.Handle("GET "+ws+"/export.gpkg", s.view(s.exportGeoPackage))
	mux.Handle("GET "+ws+"/checks", s.view(s.checks))
	mux.Handle("GET "+ws+"/export.geocrew.zip", s.view(s.exportPackage))
	mux.Handle("GET "+ws+"/comments", s.view(s.comments))
	mux.Handle("POST "+ws+"/comments", s.auth(s.open(s.addComment), anyRole)) // read-only: urgent only
	mux.Handle("DELETE "+ws+"/comments/{comment}", s.auth(s.open(s.deleteComment), writers))
	mux.Handle("PUT "+ws+"/files/{sha}", s.auth(s.open(s.putFile), writers))
	mux.Handle("GET "+ws+"/files/{sha}", s.view(s.getFile))
	mux.Handle("HEAD "+ws+"/files/{sha}", s.view(s.getFile))
	mux.Handle("GET "+ws+"/ws", s.view(s.realtime))
	mux.Handle("POST "+ws+"/view-links", s.auth(s.createViewLink, leaderOnly))
	mux.Handle("DELETE "+ws+"/view-links", s.auth(s.revokeViewLinks, anyRole))
	mux.HandleFunc("GET /view/{$}", s.viewPage)
	// Read-only MCP tools for AI clients (protocol §11). A view link is the
	// credential to hand an AI tool: read-only, expiring and revocable.
	// An AI link (§11.1) works here and nowhere else; with one the tools
	// include the first write tools.
	mux.Handle("POST "+ws+"/mcp", s.authenticateWith(s.mcpEndpoint, anyRole, true, true))
	mux.Handle("POST "+ws+"/ai-links", s.auth(s.createAILink, writers))
	mux.Handle("GET "+ws+"/push", s.auth(s.getPush, anyRole))
	mux.Handle("PUT "+ws+"/push", s.auth(s.putPush, anyRole))
	mux.Handle("DELETE "+ws+"/push", s.auth(s.deletePush, anyRole))
	var h http.Handler = noStore(mux)
	if s.LANOnly {
		h = lanOnly(h)
	}
	return s.logRequests(h)
}

// lanOnly answers only requests from loopback, private (RFC 1918, RFC 4193) or
// link-local addresses; carrier networks, their shared 100.64.0.0/10 among
// them, are refused. X-Forwarded-For is not looked at: the peer decides.
func lanOnly(next http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		host, _, err := net.SplitHostPort(r.RemoteAddr)
		ip := net.ParseIP(host)
		if err != nil || ip == nil || !(ip.IsLoopback() || ip.IsPrivate() || ip.IsLinkLocalUnicast()) {
			writeErr(w, http.StatusForbidden, "forbidden", "this server answers only its local network")
			return
		}
		next.ServeHTTP(w, r)
	})
}

// noStore keeps protocol v1 answers out of every cache (protocol v1 12.3):
// a team's data may be one members are not to keep.
func noStore(next http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if strings.HasPrefix(r.URL.Path, "/api/v1/") || strings.HasPrefix(r.URL.Path, ogcPath) {
			w.Header().Set("Cache-Control", "no-store")
		}
		next.ServeHTTP(w, r)
	})
}

type ctxKey struct{}

// member returns the authenticated member of the request.
func member(r *http.Request) store.Member {
	m, _ := r.Context().Value(ctxKey{}).(store.Member)
	return m
}

type roleCheck func(store.Role) bool

var (
	anyRole    roleCheck = func(store.Role) bool { return true }
	writers    roleCheck = store.Role.CanWrite
	leaderOnly roleCheck = func(r store.Role) bool { return r == store.RoleLeader }
)

// token reads the bearer token from the Authorization header, or from the
// access_token query parameter for WebSocket clients that cannot set headers.
func token(r *http.Request) string {
	if h := r.Header.Get("Authorization"); strings.HasPrefix(h, "Bearer ") {
		return strings.TrimSpace(h[len("Bearer "):])
	}
	if r.Header.Get("Upgrade") != "" {
		return r.URL.Query().Get("access_token")
	}
	return ""
}

// auth admits members whose role passes allowed. View links are refused:
// only routes registered with [Server.view] take them.
func (s *Server) auth(next http.HandlerFunc, allowed roleCheck) http.Handler {
	return s.authenticate(next, allowed, false)
}

// view admits any member and view links (protocol v0 §10), for routes that
// only read.
func (s *Server) view(next http.HandlerFunc) http.Handler {
	return s.authenticate(next, anyRole, true)
}

func (s *Server) authenticate(next http.HandlerFunc, allowed roleCheck, viewers bool) http.Handler {
	return s.authenticateWith(next, allowed, viewers, false)
}

func (s *Server) authenticateWith(next http.HandlerFunc, allowed roleCheck, viewers, ai bool) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		m, err := s.Store.Authenticate(r.Context(), r.PathValue("ws"), token(r))
		if err != nil {
			s.fail(w, r, err)
			return
		}
		if m.Viewer && !viewers {
			writeErr(w, http.StatusForbidden, "forbidden", "a view link can only read")
			return
		}
		if m.AI && !ai {
			writeErr(w, http.StatusForbidden, "forbidden", "an AI link only works with the MCP endpoint")
			return
		}
		if !allowed(m.Role) {
			writeErr(w, http.StatusForbidden, "forbidden", "your role does not allow this action")
			return
		}
		if !m.Viewer {
			// Someone looking at a shared link is not the member at work.
			s.touch(r.Context(), m)
		}
		next(w, r.WithContext(context.WithValue(r.Context(), ctxKey{}, m)))
	})
}

// open refuses changes to an archived workspace (protocol v0 §2.3). Reads,
// membership, view links and push subscriptions stay available.
func (s *Server) open(next http.HandlerFunc) http.HandlerFunc {
	return func(w http.ResponseWriter, r *http.Request) {
		ws, err := s.Store.Workspace(r.Context(), r.PathValue("ws"))
		if err == nil && ws.ArchivedAt != nil {
			err = store.ErrArchived
		}
		if err != nil {
			s.fail(w, r, err)
			return
		}
		next(w, r)
	}
}

// touch keeps last_seen to the minute: at most one write per member and
// minute, so busy clients cost nothing extra. Failures only log.
func (s *Server) touch(ctx context.Context, m store.Member) {
	now := time.Now().UTC().Truncate(time.Minute)
	if m.LastSeen != nil && !now.After(*m.LastSeen) {
		return
	}
	if err := s.Store.Touch(ctx, m.ID, now); err != nil {
		s.logger().Warn("touch member", "err", err)
	}
}

type statusWriter struct {
	http.ResponseWriter
	status int
}

func (w *statusWriter) WriteHeader(code int) {
	w.status = code
	w.ResponseWriter.WriteHeader(code)
}

// Unwrap lets http.ResponseController and the WebSocket upgrader reach the
// underlying connection.
func (w *statusWriter) Unwrap() http.ResponseWriter { return w.ResponseWriter }

func (s *Server) logRequests(next http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		start := time.Now()
		sw := &statusWriter{ResponseWriter: w, status: http.StatusOK}
		next.ServeHTTP(sw, r)
		// The mux records the matched pattern on r, placeholders and all.
		s.Metrics.Request(r.Method, r.Pattern, sw.status, time.Since(start))
		// The path never contains tokens; query strings may, so they are not logged.
		s.logger().Info("request", "method", r.Method, "path", r.URL.Path, "status", sw.status,
			"duration_ms", time.Since(start).Milliseconds())
	})
}

func writeJSON(w http.ResponseWriter, status int, v any) {
	w.Header().Set("Content-Type", "application/json; charset=utf-8")
	w.WriteHeader(status)
	_ = json.NewEncoder(w).Encode(v)
}

// errorBody is the uniform error shape: a stable machine code plus a message.
type errorBody struct {
	Error   string `json:"error"`
	Message string `json:"message"`
}

func writeErr(w http.ResponseWriter, status int, code, msg string) {
	writeJSON(w, status, errorBody{code, msg})
}

// fail maps store errors to HTTP responses.
func (s *Server) fail(w http.ResponseWriter, r *http.Request, err error) {
	switch {
	case errors.Is(err, store.ErrUnauthorized):
		writeErr(w, http.StatusUnauthorized, "unauthorized", "missing, invalid or revoked token")
	case errors.Is(err, store.ErrNotFound):
		writeErr(w, http.StatusNotFound, "not_found", "not found")
	case errors.Is(err, store.ErrBadInvite):
		writeErr(w, http.StatusNotFound, "bad_invite", "invalid invite code")
	case errors.Is(err, store.ErrInvalid):
		writeErr(w, http.StatusBadRequest, "invalid", "invalid request")
	case errors.Is(err, store.ErrStale):
		writeErr(w, http.StatusConflict, "stale", "changed by someone else; reload and try again")
	case errors.Is(err, store.ErrForbidden):
		writeErr(w, http.StatusForbidden, "forbidden", "your role does not allow this action")
	case errors.Is(err, store.ErrConflict):
		writeErr(w, http.StatusConflict, "id_conflict", "this id is already used for different content")
	case errors.Is(err, store.ErrArchived):
		writeErr(w, http.StatusConflict, "archived", "this workspace is archived; a leader can reopen it")
	case errors.Is(err, store.ErrLastLeader):
		writeErr(w, http.StatusConflict, "last_leader", "a workspace must keep at least one leader")
	default:
		s.logger().Error("internal error", "path", r.URL.Path, "err", err)
		writeErr(w, http.StatusInternalServerError, "internal", "internal server error")
	}
}

func decode(w http.ResponseWriter, r *http.Request, v any) bool {
	r.Body = http.MaxBytesReader(w, r.Body, maxJSONBody)
	if err := json.NewDecoder(r.Body).Decode(v); err != nil {
		writeErr(w, http.StatusBadRequest, "bad_json", err.Error())
		return false
	}
	return true
}

type infoResp struct {
	Name           string   `json:"name"`
	Protocol       string   `json:"protocol"`
	Version        string   `json:"version"`
	Capabilities   []string `json:"capabilities"`
	MaxUploadBytes int64    `json:"max_upload_bytes"`
	MaxPushBatch   int      `json:"max_push_batch"`
}

func (s *Server) info(w http.ResponseWriter, r *http.Request) {
	var maxUpload int64
	if s.Files != nil {
		maxUpload = s.Files.MaxSize
	}
	caps := append([]string{}, Capabilities...)
	if !s.DisableCreate {
		caps = append(caps, "create")
	}
	if s.Push != nil {
		caps = append(caps, "push")
	}
	writeJSON(w, http.StatusOK, infoResp{s.Name, ProtocolVersion, s.Version, caps, maxUpload, s.MaxPushFeatures})
}
