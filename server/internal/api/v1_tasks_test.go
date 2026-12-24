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

// Tasks over HTTP (protocol 14): the JSON, the errors, and who is told on
// the realtime channel (14.4).
func TestV1Tasks(t *testing.T) {
	e := newEnv(t)
	var leader, a, b v1JoinedResp
	e.call("POST", "/api/v1/workspaces", "", map[string]string{"name": "任务", "nickname": "组长", "device": "S24"}, &leader)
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
				if m["type"] == typ {
					return m
				}
				if m["type"] == "tasks_changed" {
					t.Fatalf("told of a task not theirs: %v", m)
				}
			}
		}
	}
	nextA, nextB := listen(a.Token), listen(b.Token)
	nextA("hello")
	nextB("hello")

	spot := map[string]any{"type": "Point", "coordinates": []float64{116.391, 39.907}}
	var task, fail map[string]any
	if st := e.call("POST", ws+"/tasks", leader.Token, map[string]any{"id": "t1", "text": "追到沟口", "due": "2026-12-24T17:00:00+08:00", "geometry": spot, "assignees": []string{a.Member.ID}}, &task); st != http.StatusCreated {
		t.Fatalf("give: %d %v", st, task)
	}
	if task["due"] != "2026-12-24T09:00:00Z" || task["ref"] != nil || task["cancelled_at"] != nil || task["can_edit"] != true || task["geometry"].(map[string]any)["type"] != "Point" {
		t.Fatalf("task: %v", task)
	}
	for _, k := range []string{"ref", "cancelled_at", "edited_at"} {
		if _, ok := task[k]; !ok {
			t.Fatalf("%s is null, not left out: %v", k, task)
		}
	}
	if got := nextA("tasks_changed"); got["seq"] != float64(1) {
		t.Fatalf("a is told: %v", got)
	}
	if st := e.call("POST", ws+"/tasks", leader.Token, map[string]any{"id": "t2", "text": "x", "geometry": spot, "assignees": []string{a.Member.ID},
		"ref": map[string]any{"kind": "feature", "layer": "l", "row": "r"}}, &fail); st != http.StatusConflict || fail["error"] != "unknown_row" {
		t.Fatalf("a feature not there: %d %v", st, fail)
	}
	if st := e.call("PUT", ws+"/tasks/t1/report", a.Token, map[string]any{"state": "done", "note": "桥边"}, &task); st != http.StatusOK || task["can_edit"] != false {
		t.Fatalf("report: %d %v", st, task)
	}
	mine := task["assignees"].([]any)[0].(map[string]any)
	if mine["state"] != "done" || mine["note"] != "桥边" || mine["at"] == nil {
		t.Fatalf("report: %v", mine)
	}
	nextA("tasks_changed")
	if st := e.call("PATCH", ws+"/tasks/t1", a.Token, map[string]any{"cancelled": true, "base_version": 1}, &fail); st != http.StatusForbidden || fail["permission"] != "assign_tasks" {
		t.Fatalf("a cancels: %d %v", st, fail)
	}
	if st := e.call("PATCH", ws+"/tasks/t1", leader.Token, map[string]any{"text": "x"}, &fail); st != http.StatusBadRequest {
		t.Fatalf("no base_version: %d %v", st, fail)
	}
	if st := e.call("PATCH", ws+"/tasks/t1", leader.Token, map[string]any{"ref": map[string]any{"kind": "feature", "layer": "l", "row": "r"}, "base_version": 1}, &fail); st != http.StatusBadRequest {
		t.Fatalf("a ref alone: %d %v", st, fail)
	}
	if st := e.call("PATCH", ws+"/tasks/t1", leader.Token, map[string]any{"due": nil, "base_version": 1}, &task); st != http.StatusOK || task["due"] != nil || task["text"] != "追到沟口" {
		t.Fatalf("no due: %d %v", st, task)
	}
	if st := e.call("PATCH", ws+"/tasks/t1", leader.Token, map[string]any{"text": "x", "base_version": 1}, &fail); st != http.StatusConflict || fail["error"] != "stale" || fail["task"].(map[string]any)["version"] != float64(2) {
		t.Fatalf("stale: %d %v", st, fail)
	}

	// Given to b instead: a hears it is gone, b of a task; b heard nothing before.
	if st := e.call("PATCH", ws+"/tasks/t1", leader.Token, map[string]any{"assignees": []string{b.Member.ID}, "base_version": 2}, &task); st != http.StatusOK {
		t.Fatalf("to b: %d %v", st, task)
	}
	if got := nextB("tasks_changed"); got["seq"] != float64(4) {
		t.Fatalf("b is told: %v", got)
	}
	var page struct {
		Tasks []map[string]any `json:"tasks"`
		Gone  []string         `json:"gone"`
		Seq   int64            `json:"seq"`
		More  *bool            `json:"more"`
	}
	if st := e.call("GET", ws+"/tasks?after=2&limit=10", a.Token, nil, &page); st != http.StatusOK || len(page.Tasks) != 0 || len(page.Gone) != 1 || page.Seq != 4 || page.More == nil {
		t.Fatalf("a's page: %d %+v", st, page)
	}
	for _, q := range []string{"limit=0", "limit=501", "after=-1", "after=x"} {
		if st := e.call("GET", ws+"/tasks?"+q, a.Token, nil, &fail); st != http.StatusBadRequest {
			t.Fatalf("%s: %d", q, st)
		}
	}
	if st := e.call("GET", ws+"/tasks/t1", a.Token, nil, &fail); st != http.StatusNotFound {
		t.Fatalf("a reads b's: %d", st)
	}
	if st := e.call("GET", ws+"/tasks/t1", b.Token, nil, &task); st != http.StatusOK || task["id"] != "t1" {
		t.Fatalf("b reads theirs: %d %v", st, task)
	}
}
