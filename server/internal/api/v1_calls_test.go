package api

import (
	"context"
	"encoding/json"
	"net/http"
	"strings"
	"testing"
	"time"

	"github.com/coder/websocket"
)

// Calls over HTTP (protocol 11.6): the JSON, the errors, and what the
// realtime channel tells the team (11.7).
func TestV1Calls(t *testing.T) {
	var srv *Server
	e := newEnvWith(t, func(s *Server) { srv = s })
	var leader, a, b v1JoinedResp
	e.call("POST", "/api/v1/workspaces", "", map[string]string{"name": "求助", "nickname": "组长", "device": "S24"}, &leader)
	e.call("POST", "/api/v1/join", "", map[string]string{"invite_code": leader.Workspace.InviteCode, "nickname": "甲", "device": "p"}, &a)
	e.call("POST", "/api/v1/join", "", map[string]string{"invite_code": leader.Workspace.InviteCode, "nickname": "乙", "device": "p"}, &b)
	ws := "/api/v1/workspaces/" + leader.Workspace.ID
	ctx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
	defer cancel()
	listen := func(token string) func(typ string) map[string]any {
		c, _, err := websocket.Dial(ctx, "ws"+strings.TrimPrefix(e.srv.URL, "http")+ws+"/ws?access_token="+token, nil)
		if err != nil {
			t.Fatal(err)
		}
		t.Cleanup(func() { c.CloseNow() })
		// The next one of the chat's types, which must be typ; its call.
		return func(typ string) map[string]any {
			t.Helper()
			for {
				_, data, err := c.Read(ctx)
				if err != nil {
					t.Fatalf("waiting for %s: %v", typ, err)
				}
				var m map[string]any
				if err := json.Unmarshal(data, &m); err != nil {
					t.Fatal(err)
				}
				switch m["type"] {
				case "hello":
					if typ == "hello" {
						return m
					}
				case "message", "message_changed", "call_due":
					if m["type"] != typ || m["channel"] != "lobby" {
						t.Fatalf("waiting for %s: %v", typ, m)
					}
					return m["message"].(map[string]any)["call"].(map[string]any)
				}
			}
		}
	}
	nextL, nextB := listen(leader.Token), listen(b.Token)
	nextL("hello")
	nextB("hello")

	var m, fail map[string]any
	place := map[string]any{"lon": 116.391, "lat": 39.907, "accuracy": 8, "at": "2026-12-24T16:00:00+08:00"}
	if st := e.call("POST", ws+"/calls", a.Token, map[string]any{"id": "h1", "kind": "help", "place": place}, &m); st != http.StatusCreated {
		t.Fatalf("help: %d %v", st, m)
	}
	call := m["call"].(map[string]any)
	for _, k := range []string{"due", "late_at", "ended_at", "ended_by"} {
		if v, ok := call[k]; !ok || v != nil {
			t.Fatalf("%s is null, not left out: %v", k, call)
		}
	}
	if _, ok := call["waiting"]; ok || len(call["answers"].([]any)) != 0 || call["place"].(map[string]any)["at"] != "2026-12-24T08:00:00Z" || m["ref"].(map[string]any)["lon"] != 116.391 {
		t.Fatalf("help: %v", m)
	}
	if got := nextB("message"); got["kind"] != "help" || got["place"].(map[string]any)["lat"] != 39.907 {
		t.Fatalf("b is told: %v", got)
	}
	nextL("message")
	if st := e.call("POST", ws+"/calls", a.Token, map[string]any{"id": "h1", "kind": "help"}, &m); st != http.StatusOK {
		t.Fatalf("again: %d %v", st, m)
	}
	if st := e.call("PUT", ws+"/calls/h1/answer", b.Token, map[string]any{"state": "coming", "text": "二十分钟到"}, &m); st != http.StatusOK {
		t.Fatalf("answer: %d %v", st, m)
	}
	// Told once for the answer, not for the call sent again; a second "seen" is not told at all.
	if got := nextL("message_changed"); got["answers"].([]any)[0].(map[string]any)["text"] != "二十分钟到" {
		t.Fatalf("the leader is told: %v", got)
	}
	nextB("message_changed")
	e.call("PUT", ws+"/calls/h1/answer", b.Token, map[string]any{"state": "seen"}, &m)
	if st := e.call("PUT", ws+"/calls/h1/place", a.Token, map[string]any{"lon": 116.392}, &fail); st != http.StatusBadRequest {
		t.Fatalf("half a place: %d %v", st, fail)
	}
	if st := e.call("PUT", ws+"/calls/h1/place", a.Token, map[string]any{"lon": 116.392, "lat": 39.908}, &m); st != http.StatusOK || m["ref"].(map[string]any)["lon"] != 116.392 {
		t.Fatalf("move: %d %v", st, m)
	}
	if got := nextB("message_changed"); got["place"].(map[string]any)["lon"] != 116.392 {
		t.Fatalf("b is told where to: %v", got)
	}
	nextL("message_changed")
	if st := e.call("DELETE", ws+"/channels/lobby/messages/h1", leader.Token, nil, &fail); st != http.StatusConflict || fail["error"] != "open_call" {
		t.Fatalf("delete: %d %v", st, fail)
	}
	if st := e.call("POST", ws+"/calls/h1/end", b.Token, map[string]any{}, &fail); st != http.StatusForbidden {
		t.Fatalf("b ends it: %d %v", st, fail)
	}
	if st := e.call("POST", ws+"/calls/h1/end", leader.Token, map[string]any{}, &m); st != http.StatusOK || m["call"].(map[string]any)["ended_by"] != leader.Member.ID {
		t.Fatalf("end: %d %v", st, m)
	}
	if got := nextB("message_changed"); got["ended_at"] == nil {
		t.Fatalf("b is told of the end: %v", got)
	}

	// A roll call: start_rollcall by name in the refusal, null-free waiting, and its time told once to everyone.
	due := time.Now().Add(time.Hour)
	if st := e.call("POST", ws+"/calls", a.Token, map[string]any{"id": "r0", "kind": "rollcall", "due": due}, &fail); st != http.StatusForbidden || fail["permission"] != "start_rollcall" {
		t.Fatalf("a calls the roll: %d %v", st, fail)
	}
	if st := e.call("POST", ws+"/calls", leader.Token, map[string]any{"id": "r1", "kind": "rollcall", "text": "报平安", "due": due}, &m); st != http.StatusCreated || len(m["call"].(map[string]any)["waiting"].([]any)) != 2 {
		t.Fatalf("roll call: %d %v", st, m)
	}
	nextB("message")
	for _, who := range []string{a.Token, b.Token} {
		if st := e.call("PUT", ws+"/calls/r1/answer", who, map[string]any{"state": "here", "place": place}, &m); st != http.StatusOK {
			t.Fatalf("here: %d %v", st, m)
		}
		nextB("message_changed")
	}
	if w, ok := m["call"].(map[string]any)["waiting"].([]any); !ok || len(w) != 0 {
		t.Fatalf("no one left is an empty list: %v", m["call"])
	}
	if n := srv.tellLateCalls(ctx, due.Add(-time.Minute)); n != 0 {
		t.Fatalf("before its time: %d", n)
	}
	if n := srv.tellLateCalls(ctx, due.Add(time.Minute)); n != 1 {
		t.Fatalf("its time: %d", n)
	}
	if got := nextB("call_due"); got["late_at"] == nil || got["kind"] != "rollcall" {
		t.Fatalf("b is told its time is up: %v", got)
	}
	if n := srv.tellLateCalls(ctx, due.Add(2*time.Minute)); n != 0 {
		t.Fatalf("told twice: %d", n)
	}
	var list struct {
		Calls []map[string]any `json:"calls"`
	}
	if st := e.call("GET", ws+"/calls", b.Token, nil, &list); st != http.StatusOK || len(list.Calls) != 2 || list.Calls[0]["id"] != "r1" {
		t.Fatalf("calls: %d %v", st, list)
	}
	if st := e.call("GET", ws+"/calls/h1", b.Token, nil, &m); st != http.StatusOK || m["id"] != "h1" {
		t.Fatalf("one: %d %v", st, m)
	}
	if st := e.call("GET", ws+"/calls/nope", b.Token, nil, &fail); st != http.StatusNotFound {
		t.Fatalf("none: %d", st)
	}
}
