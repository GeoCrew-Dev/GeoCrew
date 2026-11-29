package api

import (
	"bytes"
	"encoding/json"
	"io"
	"net/http"
	"net/http/httptest"
	"strings"
	"sync"
	"testing"
)

// A stand-in for a model service: it keeps what it was sent and answers with usage.
type fakeModel struct {
	mu     sync.Mutex
	got    []map[string]any
	auth   []string
	status int
}

func (f *fakeModel) ServeHTTP(w http.ResponseWriter, r *http.Request) {
	var body map[string]any
	json.NewDecoder(r.Body).Decode(&body)
	f.mu.Lock()
	f.got = append(f.got, body)
	f.auth = append(f.auth, r.Header.Get("Authorization"))
	status := f.status
	f.mu.Unlock()
	if r.URL.Path != "/v1/chat/completions" {
		http.NotFound(w, r)
		return
	}
	if status != 0 {
		w.WriteHeader(status)
		io.WriteString(w, `{"error": {"message": "boom"}}`)
		return
	}
	io.WriteString(w, `{"choices": [{"message": {"role": "assistant", "content": "好"}}], "usage": {"prompt_tokens": 10, "completion_tokens": 5}}`)
}

// The team's model service (protocol 13): the leader sets it, members ask through the server within their quotas,
// the key never comes out, and only what is allowed goes on to the service.
func TestV1TeamAI(t *testing.T) {
	model := &fakeModel{}
	up := httptest.NewServer(model)
	defer up.Close()
	e := newEnvWith(t, func(s *Server) { s.AIAllowPrivate = true }) // the fake service is on this machine
	var leader, member v1JoinedResp
	e.call("POST", "/api/v1/workspaces", "", map[string]string{"name": "AI", "nickname": "组长", "device": "S24"}, &leader)
	e.call("POST", "/api/v1/join", "", map[string]string{"invite_code": leader.Workspace.InviteCode, "nickname": "甲", "device": "p"}, &member)
	ws := "/api/v1/workspaces/" + leader.Workspace.ID
	chat := map[string]any{"model": "evil", "stream": true, "secret": 1, "max_tokens": 99999,
		"messages": []map[string]string{{"role": "user", "content": "新建图层"}}, "tools": []any{}}

	var view map[string]any
	if st := e.call("GET", ws+"/ai", member.Token, nil, &view); st != 200 || view["enabled"] != false || view["base_url"] != nil {
		t.Fatalf("nothing set: %d %v", st, view)
	}
	var fail map[string]any
	if st := e.call("POST", ws+"/ai/chat/completions", member.Token, chat, &fail); st != http.StatusConflict || fail["error"] != "ai_off" {
		t.Fatalf("off: %d %v", st, fail)
	}
	settings := map[string]any{"enabled": true, "base_url": up.URL + "/v1", "model": "team-model", "key": "sk-team-secret", "monthly_tokens": 1000, "max_tokens": 512}
	if st := e.call("PUT", ws+"/ai", member.Token, settings, &fail); st != http.StatusForbidden {
		t.Fatalf("a member sets it: %d", st)
	}
	resp := rawCall(t, e, "PUT", ws+"/ai", leader.Token, settings)
	if resp.status != 200 || strings.Contains(resp.body, "sk-team-secret") || !strings.Contains(resp.body, `"key_set":true`) {
		t.Fatalf("set: %d %s", resp.status, resp.body)
	}
	if raw := rawCall(t, e, "GET", ws+"/ai", member.Token, nil); strings.Contains(raw.body, "sk-team") || strings.Contains(raw.body, "base_url") {
		t.Fatalf("what a member is told: %s", raw.body)
	}

	for _, bad := range []map[string]any{{"messages": nil}, {"messages": "hi"}, {"messages": []any{}}} {
		if st := e.call("POST", ws+"/ai/chat/completions", member.Token, bad, &fail); st != http.StatusBadRequest {
			t.Fatalf("bad messages %v: %d", bad, st)
		}
	}
	if len(model.got) != 0 {
		t.Fatalf("the service was asked a bad request")
	}

	// Asking: the model and key are the team's, extra fields stay behind, the reply's length is capped.
	var answer map[string]any
	if st := e.call("POST", ws+"/ai/chat/completions", member.Token, chat, &answer); st != 200 || answer["choices"] == nil {
		t.Fatalf("ask: %d %v", st, answer)
	}
	sent := model.got[0]
	if sent["model"] != "team-model" || sent["stream"] != nil || sent["secret"] != nil || sent["max_tokens"] != float64(512) || sent["tools"] == nil {
		t.Fatalf("forwarded: %v", sent)
	}
	if model.auth[0] != "Bearer sk-team-secret" {
		t.Fatalf("key: %q", model.auth[0])
	}
	e.call("GET", ws+"/ai", member.Token, nil, &view)
	used := view["used"].(map[string]any)
	if used["requests"] != float64(1) || used["tokens"] != float64(15) || view["monthly_tokens"] != float64(1000) {
		t.Fatalf("use: %v", view)
	}

	// A member's own quota: used up, the next request is refused before the service is asked.
	if st := e.call("PUT", ws+"/ai/quotas/"+member.Member.ID, leader.Token, map[string]any{"monthly_tokens": 15}, nil); st != 200 {
		t.Fatalf("quota: %d", st)
	}
	if st := e.call("POST", ws+"/ai/chat/completions", member.Token, chat, &fail); st != http.StatusTooManyRequests || fail["error"] != "quota_exceeded" {
		t.Fatalf("over quota: %d %v", st, fail)
	}
	if len(model.got) != 1 {
		t.Fatalf("the service was asked over quota")
	}
	var lead map[string]any
	e.call("GET", ws+"/ai", leader.Token, nil, &lead)
	if members, _ := lead["members"].([]any); len(members) != 2 {
		t.Fatalf("the leader sees everyone's use: %v", lead)
	}
	// The leader with a quota of their own is still told the team's.
	if st := e.call("PUT", ws+"/ai/quotas/"+leader.Member.ID, leader.Token, map[string]any{"monthly_tokens": 0}, nil); st != 200 {
		t.Fatalf("leader's quota: %d", st)
	}
	e.call("GET", ws+"/ai", leader.Token, nil, &lead)
	if lead["monthly_tokens"] != float64(0) || lead["team_monthly_tokens"] != float64(1000) {
		t.Fatalf("the team's quota for the leader: %v", lead)
	}
	if raw := rawCall(t, e, "GET", ws+"/ai", member.Token, nil); strings.Contains(raw.body, "team_monthly_tokens") {
		t.Fatalf("a member is told the team's quota field: %s", raw.body)
	}
	if st := e.call("PUT", ws+"/ai/quotas/"+leader.Member.ID, leader.Token, map[string]any{"monthly_tokens": nil}, nil); st != 200 {
		t.Fatalf("leader's quota back: %d", st)
	}

	// The service failing: a 502, without the key.
	model.mu.Lock()
	model.status = http.StatusInternalServerError
	model.mu.Unlock()
	if raw := rawCall(t, e, "POST", ws+"/ai/chat/completions", leader.Token, chat); raw.status != http.StatusBadGateway || strings.Contains(raw.body, "sk-team") {
		t.Fatalf("upstream failing: %d %s", raw.status, raw.body)
	}
}

// Without -ai-allow-private the service must be https on a public address, checked where it connects (protocol 13.4).
func TestV1TeamAIGuardsTheServersNetwork(t *testing.T) {
	model := &fakeModel{}
	up := httptest.NewTLSServer(model)
	defer up.Close()
	e := newEnv(t)
	var leader v1JoinedResp
	e.call("POST", "/api/v1/workspaces", "", map[string]string{"name": "AI", "nickname": "组长", "device": "S24"}, &leader)
	ws := "/api/v1/workspaces/" + leader.Workspace.ID
	var fail map[string]any
	if st := e.call("PUT", ws+"/ai", leader.Token, map[string]any{"enabled": true, "base_url": "http://models.example/v1", "model": "m", "key": "k"}, &fail); st != http.StatusBadRequest {
		t.Fatalf("plain http: %d %v", st, fail)
	}
	// An https address on this machine is set, but never reached.
	if st := e.call("PUT", ws+"/ai", leader.Token, map[string]any{"enabled": true, "base_url": up.URL + "/v1", "model": "m", "key": "k"}, nil); st != 200 {
		t.Fatalf("set: %d", st)
	}
	chat := map[string]any{"messages": []map[string]string{{"role": "user", "content": "hi"}}}
	if st := e.call("POST", ws+"/ai/chat/completions", leader.Token, chat, &fail); st != http.StatusBadGateway || fail["error"] != "upstream" {
		t.Fatalf("this machine's address: %d %v", st, fail)
	}
	if len(model.got) != 0 {
		t.Fatalf("the server reached its own network")
	}
	// The refusal is the address guard's, before any connection, not the test certificate's.
	plain := httptest.NewServer(model)
	defer plain.Close()
	if _, err := (&Server{}).aiClient().Get(plain.URL); err == nil || !strings.Contains(err.Error(), "not a public address") {
		t.Fatalf("the guard let it through: %v", err)
	}
	if _, err := (&Server{AIAllowPrivate: true}).aiClient().Get(plain.URL + "/v1/chat/completions"); err != nil {
		t.Fatalf("allowed private addresses: %v", err)
	}
}

type rawReply struct {
	status int
	body   string
	header http.Header
}

// rawCall is a request whose answer is read as it came, to look for what must not be in it.
func rawCall(t *testing.T, e *env, method, path, token string, body any) rawReply {
	t.Helper()
	var r io.Reader
	if body != nil {
		b, _ := json.Marshal(body)
		r = bytes.NewReader(b)
	}
	req, _ := http.NewRequest(method, e.srv.URL+path, r)
	req.Header.Set("Authorization", "Bearer "+token)
	resp, err := http.DefaultClient.Do(req)
	if err != nil {
		t.Fatal(err)
	}
	defer resp.Body.Close()
	b, _ := io.ReadAll(resp.Body)
	return rawReply{resp.StatusCode, string(b), resp.Header}
}
