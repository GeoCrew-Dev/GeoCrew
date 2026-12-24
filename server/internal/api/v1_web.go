package api

import (
	"crypto/rand"
	"encoding/hex"
	"net/http"
	"net/url"
	"strings"
	"sync"
	"time"

	"github.com/GeoCrew-Dev/GeoCrew/server/internal/store"
)

// The web console's sign-in (protocol v1 section 12): a browser gets a code,
// a member's phone approves it, adding a device for that member, and the
// browser holds the device's token in an HttpOnly cookie.

const (
	// sessionCookie holds "<workspace>:<token>" of a browser's device.
	sessionCookie = "geocrew_session"
	// webHeader marks a browser's own request: cookie requests that change
	// something need it, which a page of another site cannot send.
	webHeader = "X-GeoCrew-Web"
	// webLoginTTL is how long a login code waits for a phone.
	webLoginTTL = 5 * time.Minute
	// codeAlphabet is the invite codes' (protocol 3.4): no 0, O, 1, I.
	codeAlphabet = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
)

type webLogin struct {
	id, code, device string
	expires          time.Time
	// Set once a phone approved: whose device it is, and its token.
	workspace, member, token string
}

// webLogins keeps pending logins in memory: they last minutes, and a
// restart only means asking for a new code.
type webLogins struct {
	mu     sync.Mutex
	byID   map[string]*webLogin
	byCode map[string]*webLogin
}

func (l *webLogins) sweep(now time.Time) {
	for id, w := range l.byID {
		if now.After(w.expires) {
			delete(l.byID, id)
			delete(l.byCode, w.code)
		}
	}
}

func (s *Server) v1WebRoutes(mux *http.ServeMux, joins *limiter) {
	s.web = &webLogins{byID: map[string]*webLogin{}, byCode: map[string]*webLogin{}}
	mux.HandleFunc("POST /api/v1/web/logins", s.limited(joins, s.v1WebLoginStart))
	mux.HandleFunc("POST /api/v1/web/logins/{id}/claim", s.v1WebLoginClaim)
	mux.HandleFunc("GET /api/v1/web/session", s.v1WebSession)
	mux.HandleFunc("POST /api/v1/web/logout", s.v1WebLogout)
	mux.Handle("POST /api/v1/workspaces/{ws}/web-logins", s.v1Auth(s.v1WebLoginApprove))
	mux.Handle("GET /api/v1/workspaces/{ws}/web-logins/{code}", s.v1Auth(s.v1WebLoginPreview))
}

func randomText(n int, alphabet string) string {
	b := make([]byte, n)
	rand.Read(b)
	for i := range b {
		b[i] = alphabet[int(b[i])%len(alphabet)]
	}
	return string(b)
}

func normalizeLoginCode(c string) string {
	return strings.ToUpper(strings.NewReplacer(" ", "", "-", "").Replace(strings.TrimSpace(c)))
}

func (s *Server) v1WebLoginStart(w http.ResponseWriter, r *http.Request) {
	var req struct {
		Device string `json:"device"`
	}
	if !decode(w, r, &req) {
		return
	}
	device, ok := v1Text(req.Device)
	if !ok {
		writeErr(w, http.StatusBadRequest, "invalid", "device is 1 to 64 characters")
		return
	}
	raw := make([]byte, 16)
	rand.Read(raw)
	now := time.Now()
	login := &webLogin{id: hex.EncodeToString(raw), device: device, expires: now.Add(webLoginTTL)}
	s.web.mu.Lock()
	s.web.sweep(now)
	for {
		login.code = randomText(8, codeAlphabet)
		if s.web.byCode[login.code] == nil {
			break
		}
	}
	s.web.byID[login.id] = login
	s.web.byCode[login.code] = login
	s.web.mu.Unlock()
	writeJSON(w, http.StatusCreated, map[string]any{"id": login.id, "code": login.code, "expires_at": login.expires.UTC()})
}

func (s *Server) v1WebLoginApprove(w http.ResponseWriter, r *http.Request) {
	var req struct {
		Code string `json:"code"`
	}
	if !decode(w, r, &req) {
		return
	}
	who := v1Who(r)
	code := normalizeLoginCode(req.Code)
	s.web.mu.Lock()
	s.web.sweep(time.Now())
	login := s.web.byCode[code]
	// Taken out of the codes at once: two phones cannot both approve it.
	if login != nil {
		delete(s.web.byCode, code)
	}
	s.web.mu.Unlock()
	if login == nil {
		writeErr(w, http.StatusNotFound, "bad_code", "the login code is wrong, used or out of time")
		return
	}
	j, err := s.V1.AddDevice(r.Context(), r.PathValue("ws"), who.Member.ID, login.device)
	if err != nil {
		// Not approved after all: the code stands for another try.
		s.web.mu.Lock()
		s.web.byCode[code] = login
		s.web.mu.Unlock()
		s.v1Fail(w, r, err)
		return
	}
	s.web.mu.Lock()
	login.workspace, login.member, login.token = j.Workspace.ID, j.Member.ID, j.Token
	s.web.mu.Unlock()
	// The member's other devices hear of the new one.
	s.Live.MembersChanged(j.Workspace.ID)
	s.v1DeviceAdded(j.Workspace.ID, j.Member.ID, j.Device, "web_login", who.Device.ID)
	writeJSON(w, http.StatusOK, map[string]any{"device": map[string]any{"id": j.Device.ID, "device": j.Device.Name, "created_at": j.Device.CreatedAt.UTC()}})
}

// v1WebLoginPreview tells the phone which browser a code is for, before it is approved.
func (s *Server) v1WebLoginPreview(w http.ResponseWriter, r *http.Request) {
	code := normalizeLoginCode(r.PathValue("code"))
	s.web.mu.Lock()
	s.web.sweep(time.Now())
	login := s.web.byCode[code]
	var device string
	var expires time.Time
	if login != nil {
		device, expires = login.device, login.expires
	}
	s.web.mu.Unlock()
	if login == nil {
		writeErr(w, http.StatusNotFound, "bad_code", "the login code is wrong, used or out of time")
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"device": device, "expires_at": expires.UTC()})
}

func (s *Server) v1WebLoginClaim(w http.ResponseWriter, r *http.Request) {
	id := r.PathValue("id")
	s.web.mu.Lock()
	s.web.sweep(time.Now())
	login := s.web.byID[id]
	approved := login != nil && login.token != ""
	if approved {
		delete(s.web.byID, id) // claimed once
	}
	s.web.mu.Unlock()
	switch {
	case login == nil:
		writeErr(w, http.StatusNotFound, "not_found", "no such login, or out of time")
	case !approved:
		writeJSON(w, http.StatusAccepted, map[string]string{"status": "waiting"})
	default:
		http.SetCookie(w, &http.Cookie{
			Name: sessionCookie, Value: login.workspace + ":" + login.token, Path: "/",
			HttpOnly: true, SameSite: http.SameSiteStrictMode, Secure: r.TLS != nil,
		})
		writeJSON(w, http.StatusOK, map[string]string{"workspace": login.workspace, "member": login.member})
	}
}

// session is the browser's cookie: its workspace and token, or "" when none.
func session(r *http.Request) (workspace, token string) {
	c, err := r.Cookie(sessionCookie)
	if err != nil {
		return "", ""
	}
	ws, tok, ok := strings.Cut(c.Value, ":")
	if !ok {
		return "", ""
	}
	return ws, tok
}

func (s *Server) v1WebSession(w http.ResponseWriter, r *http.Request) {
	ws, tok := session(r)
	m, _, err := s.V1.Authenticate(r.Context(), ws, tok)
	if err != nil {
		s.v1Fail(w, r, store.ErrUnauthorized)
		return
	}
	writeJSON(w, http.StatusOK, map[string]string{"workspace": ws, "member": m.ID, "nickname": m.Nickname})
}

func (s *Server) v1WebLogout(w http.ResponseWriter, r *http.Request) {
	if r.Header.Get(webHeader) != "1" {
		writeErr(w, http.StatusForbidden, "forbidden", "a browser's own request carries "+webHeader)
		return
	}
	ws, tok := session(r)
	m, d, err := s.V1.Authenticate(r.Context(), ws, tok)
	if err != nil {
		s.v1Fail(w, r, store.ErrUnauthorized)
		return
	}
	if err := s.V1.RevokeDevice(r.Context(), ws, m.ID, d.ID); err != nil {
		s.v1Fail(w, r, err)
		return
	}
	s.Live.KickDevice(ws, d.ID)
	http.SetCookie(w, &http.Cookie{Name: sessionCookie, Value: "", Path: "/", MaxAge: -1, HttpOnly: true, SameSite: http.SameSiteStrictMode, Secure: r.TLS != nil})
	w.WriteHeader(http.StatusNoContent)
}

// sameOrigin reports whether a request's Origin names the host it was sent
// to (protocol 12.2): a page of another site cannot open a cookie WebSocket.
func sameOrigin(r *http.Request) bool {
	o, err := url.Parse(r.Header.Get("Origin"))
	if err != nil || o.Host == "" {
		return false
	}
	h := &url.URL{Scheme: o.Scheme, Host: r.Host}
	return strings.EqualFold(o.Hostname(), h.Hostname()) && portOf(o) == portOf(h)
}

// portOf is the URL's port, the scheme's default when it names none.
func portOf(u *url.URL) string {
	if p := u.Port(); p != "" {
		return p
	}
	if u.Scheme == "https" || u.Scheme == "wss" {
		return "443"
	}
	return "80"
}
