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

// Reviews over HTTP (protocol 15): the JSON, the errors, and that everyone is
// told on the realtime channel, of a change to a reviewed row too (15.4).
func TestV1Reviews(t *testing.T) {
	e := newEnv(t)
	var leader, a v1JoinedResp
	e.call("POST", "/api/v1/workspaces", "", map[string]string{"name": "审核", "nickname": "组长", "device": "S24"}, &leader)
	e.call("POST", "/api/v1/join", "", map[string]string{"invite_code": leader.Workspace.InviteCode, "nickname": "甲", "device": "p"}, &a)
	ws := "/api/v1/workspaces/" + leader.Workspace.ID
	ctx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
	defer cancel()
	c, _, err := websocket.Dial(ctx, "ws"+strings.TrimPrefix(e.srv.URL, "http")+ws+"/ws?access_token="+a.Token, nil)
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { c.CloseNow() })
	// until reads the channel up to the first message of type typ, and counts those told of reviews on the way.
	until := func(typ string) (m map[string]any, told int) {
		t.Helper()
		for {
			_, data, err := c.Read(ctx)
			if err != nil {
				t.Fatalf("waiting for %s: %v", typ, err)
			}
			m = nil
			if err := json.Unmarshal(data, &m); err != nil {
				t.Fatal(err)
			}
			if m["type"] == typ {
				return m, told
			}
			if m["type"] == "reviews_changed" {
				told++
			}
		}
	}
	until("hello")

	layer, row := "00000000-0000-4000-8000-000000000001", "00000000-0000-4000-8000-000000000002"
	if st := e.call("POST", ws+"/layers", leader.Token, map[string]any{"id": layer, "name": "点", "geometry_type": "Point", "crs": "EPSG:4490",
		"fields": []any{map[string]any{"id": "f1", "name": "点名", "type": "string"}}}, nil); st >= 300 {
		t.Fatalf("layer: %d", st)
	}
	push := func(id, value string) float64 {
		t.Helper()
		var out map[string]any
		now := time.Now().UTC()
		if st := e.call("POST", ws+"/rows", a.Token, map[string]any{"client_now": now, "changes": []any{map[string]any{"id": "00000000-0000-4000-8000-0000000001" + id, "layer": layer, "row": row,
			"base_seq": 100, "set": map[string]any{"f1": map[string]any{"value": value, "edited_at": now}}}}}, &out); st != http.StatusOK {
			t.Fatalf("push: %d %v", st, out)
		}
		return out["seq"].(float64)
	}
	seq := push("01", "D001")
	if st := e.call("PUT", ws+"/reviews/layers/"+layer, a.Token, map[string]any{"on": true}, nil); st != http.StatusForbidden {
		t.Fatalf("a member: %d", st)
	}
	if st := e.call("PUT", ws+"/reviews/layers/"+layer, leader.Token, map[string]any{}, nil); st != http.StatusBadRequest {
		t.Fatalf("on left out: %d", st)
	}
	var layers struct{ Layers []string }
	if st := e.call("PUT", ws+"/reviews/layers/"+layer, leader.Token, map[string]any{"on": true}, &layers); st != http.StatusOK || len(layers.Layers) != 1 {
		t.Fatalf("on: %d %v", st, layers)
	}
	if m, _ := until("reviews_changed"); m["seq"] != float64(1) {
		t.Fatalf("told of the layer: %v", m)
	}
	rows := []any{map[string]any{"layer": layer, "row": row}, map[string]any{"layer": layer, "row": "gone"}}
	var fail map[string]any
	if st := e.call("POST", ws+"/reviews", leader.Token, map[string]any{"state": "passed", "rows": rows}, &fail); st != http.StatusBadRequest {
		t.Fatalf("no base_seq: %d %v", st, fail)
	}
	if st := e.call("POST", ws+"/reviews", a.Token, map[string]any{"state": "passed", "base_seq": seq, "rows": rows}, &fail); st != http.StatusForbidden || fail["permission"] != "review" {
		t.Fatalf("a reviews: %d %v", st, fail)
	}
	var out struct {
		Reviews []map[string]any
		Refused []map[string]any
		Seq     int64
	}
	if st := e.call("POST", ws+"/reviews", leader.Token, map[string]any{"state": "returned", "note": "缺产状", "base_seq": seq, "rows": rows}, &out); st != http.StatusOK || len(out.Reviews) != 1 || len(out.Refused) != 1 || out.Seq != 2 {
		t.Fatalf("return: %d %+v", st, out)
	}
	verdict := out.Reviews[0]["verdict"].(map[string]any)
	if out.Reviews[0]["layer"] != layer || out.Reviews[0]["state"] != "returned" || verdict["note"] != "缺产状" || verdict["by"] != leader.Member.ID || out.Refused[0]["error"] != "unknown_row" || out.Refused[0]["row"] != "gone" {
		t.Fatalf("return: %+v", out)
	}
	until("reviews_changed")

	// Changed by its collector: pending again, and told of; changed once more, there is nothing new to tell.
	push("02", "D001a")
	if m, _ := until("reviews_changed"); m["seq"] != float64(3) {
		t.Fatalf("pending again: %v", m)
	}
	var page struct {
		Layers  []string
		Reviews []map[string]any
		Seq     int64
		More    *bool
	}
	if st := e.call("GET", ws+"/reviews?after=2&limit=10", a.Token, nil, &page); st != http.StatusOK || len(page.Layers) != 1 || len(page.Reviews) != 1 || page.Reviews[0]["state"] != "pending" || page.Seq != 3 || page.More == nil {
		t.Fatalf("a reads: %d %+v", st, page)
	}
	push("03", "D001b")
	e.call("PATCH", ws, leader.Token, map[string]any{"name": "改名"}, nil)
	if _, told := until("workspace_changed"); told != 0 {
		t.Fatalf("told %d times of nothing", told)
	}
	for _, q := range []string{"limit=0", "limit=1001", "after=-1", "after=x"} {
		if st := e.call("GET", ws+"/reviews?"+q, a.Token, nil, &fail); st != http.StatusBadRequest {
			t.Fatalf("%s: %d", q, st)
		}
	}
	// Someone who made nothing has null for no verdict, not nothing at all.
	if st := e.call("POST", ws+"/reviews", leader.Token, map[string]any{"state": "pending", "base_seq": 1000, "rows": rows[:1]}, &out); st != http.StatusOK || len(out.Reviews) != 1 {
		t.Fatalf("take back: %d %+v", st, out)
	}
	if v, ok := out.Reviews[0]["verdict"]; !ok || v != nil {
		t.Fatalf("no verdict is null: %+v", out.Reviews[0])
	}
}
