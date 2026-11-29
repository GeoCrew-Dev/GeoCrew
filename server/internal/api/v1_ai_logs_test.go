package api

import (
	"context"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
	"time"

	"github.com/coder/websocket"
)

// The leader's record of what members ask (protocol 13.3): everyone is told
// it is on, the team hears when it changes, each answer says whether it was
// kept, only the leader reads it, and turning it off deletes it.
func TestV1AILogs(t *testing.T) {
	ctx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
	defer cancel()
	up := httptest.NewServer(&fakeModel{})
	defer up.Close()
	e := newEnvWith(t, func(s *Server) { s.AIAllowPrivate = true })
	var leader, member v1JoinedResp
	e.call("POST", "/api/v1/workspaces", "", map[string]string{"name": "AI", "nickname": "组长", "device": "S24"}, &leader)
	e.call("POST", "/api/v1/join", "", map[string]string{"invite_code": leader.Workspace.InviteCode, "nickname": "甲", "device": "p"}, &member)
	ws := "/api/v1/workspaces/" + leader.Workspace.ID
	settings := map[string]any{"enabled": true, "base_url": up.URL + "/v1", "model": "team-model", "key": "sk-team-secret"}
	if st := e.call("PUT", ws+"/ai", leader.Token, settings, nil); st != 200 {
		t.Fatalf("set: %d", st)
	}
	chat := map[string]any{"messages": []map[string]string{{"role": "user", "content": "新建图层"}},
		"tools": []any{map[string]any{"type": "function", "function": map[string]any{"name": "layer__create", "description": "long words"}}}}

	var view struct {
		Logging struct {
			Enabled bool    `json:"enabled"`
			Days    int     `json:"days"`
			Since   *string `json:"since"`
		} `json:"logging"`
	}
	if st := e.call("GET", ws+"/ai", member.Token, nil, &view); st != 200 || view.Logging.Enabled || view.Logging.Days != 7 || view.Logging.Since != nil {
		t.Fatalf("off at first: %d %+v", st, view)
	}
	if raw := rawCall(t, e, "POST", ws+"/ai/chat/completions", member.Token, chat); raw.status != 200 || raw.header.Get("X-GeoCrew-AI-Logged") != "0" {
		t.Fatalf("not kept: %d %v", raw.status, raw.header)
	}

	mc, _, err := websocket.Dial(ctx, "ws"+strings.TrimPrefix(e.srv.URL, "http")+ws+"/ws?access_token="+member.Token, nil)
	if err != nil {
		t.Fatal(err)
	}
	defer mc.CloseNow()
	next := func(typ string) {
		t.Helper()
		for {
			_, data, err := mc.Read(ctx)
			if err != nil {
				t.Fatalf("waiting for %s: %v", typ, err)
			}
			var m map[string]any
			json.Unmarshal(data, &m)
			if m["type"] == typ {
				return
			}
		}
	}
	next("hello")

	var fail map[string]any
	if st := e.call("PUT", ws+"/ai/logging", member.Token, map[string]any{"enabled": true}, &fail); st != http.StatusForbidden {
		t.Fatalf("a member turns it on: %d", st)
	}
	if st := e.call("PUT", ws+"/ai/logging", leader.Token, map[string]any{"enabled": true, "days": 31}, &fail); st != http.StatusBadRequest {
		t.Fatalf("31 days: %d %v", st, fail)
	}
	if st := e.call("PUT", ws+"/ai/logging", leader.Token, map[string]any{"enabled": true, "days": 3}, &view); st != 200 || !view.Logging.Enabled || view.Logging.Days != 3 || view.Logging.Since == nil {
		t.Fatalf("on: %d %+v", st, view)
	}
	next("ai_changed")
	if st := e.call("GET", ws+"/ai", member.Token, nil, &view); st != 200 || !view.Logging.Enabled {
		t.Fatalf("the member is told: %+v", view)
	}

	if raw := rawCall(t, e, "POST", ws+"/ai/chat/completions", member.Token, chat); raw.status != 200 || raw.header.Get("X-GeoCrew-AI-Logged") != "1" {
		t.Fatalf("kept: %d %v", raw.status, raw.header)
	}
	if st := e.call("GET", ws+"/ai/logs", member.Token, nil, &fail); st != http.StatusForbidden {
		t.Fatalf("a member reads the record: %d", st)
	}
	if st := e.call("GET", ws+"/ai/logs?limit=0", leader.Token, nil, &fail); st != http.StatusBadRequest {
		t.Fatalf("limit 0: %d", st)
	}
	var logs []struct {
		ID      string `json:"id"`
		Member  string `json:"member"`
		Request struct {
			Messages []map[string]string `json:"messages"`
			Tools    []string            `json:"tools"`
		} `json:"request"`
		Reply map[string]any `json:"reply"`
	}
	if st := e.call("GET", ws+"/ai/logs?member="+member.Member.ID, leader.Token, nil, &logs); st != 200 || len(logs) != 1 || logs[0].Member != member.Member.ID ||
		logs[0].Request.Messages[0]["content"] != "新建图层" || len(logs[0].Request.Tools) != 1 || logs[0].Request.Tools[0] != "layer__create" || logs[0].Reply["choices"] == nil {
		t.Fatalf("the record: %d %+v", st, logs)
	}
	if raw := rawCall(t, e, "GET", ws+"/ai/logs", leader.Token, nil); strings.Contains(raw.body, "long words") || strings.Contains(raw.body, "sk-team") {
		t.Fatalf("kept more than it should: %s", raw.body)
	}

	if st := e.call("PUT", ws+"/ai/logging", leader.Token, map[string]any{"enabled": false}, &view); st != 200 || view.Logging.Enabled || view.Logging.Since != nil {
		t.Fatalf("off: %d %+v", st, view)
	}
	next("ai_changed")
	if st := e.call("GET", ws+"/ai/logs", leader.Token, nil, &logs); st != 200 || len(logs) != 0 {
		t.Fatalf("deleted when off: %d %+v", st, logs)
	}
}
