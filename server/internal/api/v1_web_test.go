package api

import (
	"bytes"
	"context"
	"encoding/json"
	"net/http"
	"net/http/cookiejar"
	"strings"
	"testing"
	"time"

	"github.com/GeoCrew-Dev/GeoCrew/server/internal/webui"
	"github.com/coder/websocket"
)

// The web console's sign-in (protocol 12): a code a phone approves, the session cookie, and what guards it.
func TestV1WebLogin(t *testing.T) {
	e := newEnv(t)
	var leader, member v1JoinedResp
	e.call("POST", "/api/v1/workspaces", "", map[string]string{"name": "网页", "nickname": "组长", "device": "S24"}, &leader)
	e.call("POST", "/api/v1/join", "", map[string]string{"invite_code": leader.Workspace.InviteCode, "nickname": "甲", "device": "p"}, &member)
	ws := "/api/v1/workspaces/" + leader.Workspace.ID

	jar, _ := cookiejar.New(nil)
	browser := &http.Client{Jar: jar}
	do := func(method, path string, body any, header map[string]string) (*http.Response, map[string]any) {
		t.Helper()
		var b []byte
		if body != nil {
			b, _ = json.Marshal(body)
		}
		req, _ := http.NewRequest(method, e.srv.URL+path, bytes.NewReader(b))
		for k, v := range header {
			req.Header.Set(k, v)
		}
		resp, err := browser.Do(req)
		if err != nil {
			t.Fatal(err)
		}
		defer resp.Body.Close()
		var out map[string]any
		json.NewDecoder(resp.Body).Decode(&out)
		return resp, out
	}

	var info struct {
		Capabilities []string `json:"capabilities"`
	}
	e.call("GET", "/api/v1/info", "", nil, &info)
	if !strings.Contains(strings.Join(info.Capabilities, ","), "web") {
		t.Fatalf("web is served: %v", info.Capabilities)
	}
	resp, login := do("POST", "/api/v1/web/logins", map[string]string{"device": "Windows · Chrome"}, nil)
	code, _ := login["code"].(string)
	if resp.StatusCode != http.StatusCreated || len(code) != 8 || len(login["id"].(string)) != 32 {
		t.Fatalf("start: %d %v", resp.StatusCode, login)
	}
	if resp.Header.Get("Cache-Control") != "no-store" {
		t.Fatalf("cache: %q", resp.Header.Get("Cache-Control"))
	}
	claim := "/api/v1/web/logins/" + login["id"].(string) + "/claim"
	if resp, _ := do("POST", claim, nil, nil); resp.StatusCode != http.StatusAccepted {
		t.Fatalf("waiting: %d", resp.StatusCode)
	}
	var fail map[string]any
	if st := e.call("POST", ws+"/web-logins", member.Token, map[string]string{"code": "WRONGCOD"}, &fail); st != http.StatusNotFound || fail["error"] != "bad_code" {
		t.Fatalf("a wrong code: %d %v", st, fail)
	}
	var preview map[string]any
	if st := e.call("GET", ws+"/web-logins/"+strings.ToLower(code), member.Token, nil, &preview); st != http.StatusOK || preview["device"] != "Windows · Chrome" {
		t.Fatalf("preview: %d %v", st, preview)
	}
	if st := e.call("GET", ws+"/web-logins/"+code, "", nil, &fail); st != http.StatusUnauthorized {
		t.Fatalf("preview without a token: %d", st)
	}
	var approved map[string]any
	lower := strings.ToLower(code[:4]) + "-" + code[4:]
	if st := e.call("POST", ws+"/web-logins", member.Token, map[string]string{"code": lower}, &approved); st != http.StatusOK {
		t.Fatalf("approve: %d %v", st, approved)
	}
	if st := e.call("POST", ws+"/web-logins", leader.Token, map[string]string{"code": code}, &fail); st != http.StatusNotFound {
		t.Fatalf("a code used twice: %d", st)
	}
	resp, got := do("POST", claim, nil, nil)
	if resp.StatusCode != http.StatusOK || got["member"] != member.Member.ID {
		t.Fatalf("claim: %d %v", resp.StatusCode, got)
	}
	var cookie *http.Cookie
	for _, c := range resp.Cookies() {
		if c.Name == "geocrew_session" {
			cookie = c
		}
	}
	if cookie == nil || !cookie.HttpOnly || cookie.SameSite != http.SameSiteStrictMode {
		t.Fatalf("cookie: %+v", cookie)
	}
	if resp, _ := do("POST", claim, nil, nil); resp.StatusCode != http.StatusNotFound {
		t.Fatalf("claimed twice: %d", resp.StatusCode)
	}

	// The cookie signs the browser in as the member; a change needs the browser's own header.
	if resp, s := do("GET", "/api/v1/web/session", nil, nil); resp.StatusCode != http.StatusOK || s["nickname"] != "甲" {
		t.Fatalf("session: %d %v", resp.StatusCode, s)
	}
	if resp, _ := do("GET", ws+"/channels", nil, nil); resp.StatusCode != http.StatusOK {
		t.Fatalf("read with the cookie: %d", resp.StatusCode)
	}
	msg := map[string]any{"id": "w1", "text": "后方收到"}
	if resp, _ := do("POST", ws+"/channels/lobby/messages", msg, nil); resp.StatusCode != http.StatusForbidden {
		t.Fatalf("a change without the header: %d", resp.StatusCode)
	}
	if resp, _ := do("POST", ws+"/channels/lobby/messages", msg, map[string]string{"X-GeoCrew-Web": "1"}); resp.StatusCode != http.StatusCreated {
		t.Fatalf("a change with it: %d", resp.StatusCode)
	}

	// A cookie WebSocket needs the page to be this server's.
	ctx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
	defer cancel()
	wsURL := "ws" + strings.TrimPrefix(e.srv.URL, "http") + ws + "/ws"
	head := func(origin string) http.Header {
		return http.Header{"Cookie": {cookie.Name + "=" + cookie.Value}, "Origin": {origin}}
	}
	if c, _, err := websocket.Dial(ctx, wsURL, &websocket.DialOptions{HTTPHeader: head("https://evil.example")}); err == nil {
		c.CloseNow()
		t.Fatal("another site's page opened the channel")
	}
	c, _, err := websocket.Dial(ctx, wsURL, &websocket.DialOptions{HTTPHeader: head(e.srv.URL)})
	if err != nil {
		t.Fatalf("the server's own page: %v", err)
	}
	c.CloseNow()

	// Signing out revokes the browser's device.
	if resp, _ := do("POST", "/api/v1/web/logout", nil, nil); resp.StatusCode != http.StatusForbidden {
		t.Fatalf("logout without the header: %d", resp.StatusCode)
	}
	if resp, _ := do("POST", "/api/v1/web/logout", nil, map[string]string{"X-GeoCrew-Web": "1"}); resp.StatusCode != http.StatusNoContent {
		t.Fatalf("logout: %d", resp.StatusCode)
	}
	req, _ := http.NewRequest("GET", e.srv.URL+"/api/v1/web/session", nil)
	req.AddCookie(cookie)
	if resp, err := http.DefaultClient.Do(req); err != nil || resp.StatusCode != http.StatusUnauthorized {
		t.Fatalf("the old cookie after logout: %v %v", err, resp.StatusCode)
	}
}

// The console's page at /: never cached, and said plainly when the server was built without it (ADR 0023).
func TestConsolePage(t *testing.T) {
	e := newEnv(t)
	resp, err := http.Get(e.srv.URL + "/")
	if err != nil {
		t.Fatal(err)
	}
	defer resp.Body.Close()
	want := http.StatusNotFound
	if webui.Built() {
		want = http.StatusOK
	}
	if resp.StatusCode != want || resp.Header.Get("Cache-Control") != "no-store" {
		t.Fatalf("page: %d %q", resp.StatusCode, resp.Header.Get("Cache-Control"))
	}
}
