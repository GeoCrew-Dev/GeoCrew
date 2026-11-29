package api

import (
	"context"
	"encoding/json"
	"net/http"
	"net/url"
	"strings"
	"testing"
	"time"

	"github.com/coder/websocket"
)

// Chat over HTTP (protocol 11): channels, messages with their JSON, errors,
// and new messages on the realtime channel (11.7).
func TestV1Chat(t *testing.T) {
	e := newEnv(t)
	var leader, member v1JoinedResp
	e.call("POST", "/api/v1/workspaces", "", map[string]string{"name": "聊天", "nickname": "组长", "device": "S24"}, &leader)
	e.call("POST", "/api/v1/join", "", map[string]string{"invite_code": leader.Workspace.InviteCode, "nickname": "甲", "device": "p"}, &member)
	ws := "/api/v1/workspaces/" + leader.Workspace.ID
	ctx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
	defer cancel()

	var info struct {
		Capabilities []string `json:"capabilities"`
	}
	e.call("GET", "/api/v1/info", "", nil, &info)
	if !strings.Contains(strings.Join(info.Capabilities, ","), "chat") {
		t.Fatalf("chat is served: %v", info.Capabilities)
	}
	var wsInfo map[string]any
	e.call("GET", ws, member.Token, nil, &wsInfo)
	if wsInfo["member_dms"] != true {
		t.Fatalf("member_dms: %v", wsInfo)
	}

	var chs []map[string]any
	if st := e.call("GET", ws+"/channels", member.Token, nil, &chs); st != http.StatusOK || len(chs) != 1 || chs[0]["id"] != "lobby" || chs[0]["name"] != "大厅" {
		t.Fatalf("channels: %d %v", st, chs)
	}
	if _, ok := chs[0]["view_roles"]; ok {
		t.Fatal("a member is told the role lists")
	}
	var refused map[string]any
	if st := e.call("POST", ws+"/channels", member.Token, map[string]any{"id": "c1", "name": "外业"}, &refused); st != http.StatusForbidden || refused["permission"] != "manage_channels" {
		t.Fatalf("a member makes a channel: %d %v", st, refused)
	}
	var ch map[string]any
	if st := e.call("POST", ws+"/channels", leader.Token, map[string]any{"id": "c1", "name": "通知", "send_roles": []string{}}, &ch); st != http.StatusCreated ||
		ch["view_roles"] != nil || ch["send_roles"] == nil {
		t.Fatalf("make: %d %v", st, ch)
	}
	if _, ok := ch["view_roles"]; !ok {
		t.Fatal("view_roles null is said to those who manage channels")
	}
	var fail map[string]any
	if st := e.call("POST", ws+"/channels", leader.Token, map[string]any{"id": "c2", "name": "通知"}, &fail); st != http.StatusConflict || fail["error"] != "name_taken" {
		t.Fatalf("the same name: %d %v", st, fail)
	}
	if st := e.call("PATCH", ws+"/channels/c1", leader.Token, map[string]any{"name": "公告", "base_version": 9}, &fail); st != http.StatusConflict || fail["error"] != "stale" || fail["channel"] == nil {
		t.Fatalf("stale: %d %v", st, fail)
	}

	// The member listens; the leader's message comes to them.
	url_ := "ws" + strings.TrimPrefix(e.srv.URL, "http") + ws + "/ws?access_token=" + member.Token
	mc, _, err := websocket.Dial(ctx, url_, nil)
	if err != nil {
		t.Fatal(err)
	}
	defer mc.CloseNow()
	next := func(typ string) map[string]any {
		t.Helper()
		for {
			_, data, err := mc.Read(ctx)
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
		}
	}
	next("hello")

	var msg map[string]any
	if st := e.call("POST", ws+"/channels/lobby/messages", leader.Token, map[string]any{"id": "m1", "text": "七点出发",
		"ref": map[string]any{"kind": "place", "lon": 116.4, "lat": 39.9}}, &msg); st != http.StatusCreated || msg["seq"] != float64(1) {
		t.Fatalf("post: %d %v", st, msg)
	}
	if got := next("message"); got["channel"] != "lobby" || got["message"].(map[string]any)["text"] != "七点出发" {
		t.Fatalf("live message: %v", got)
	}
	if st := e.call("POST", ws+"/channels/lobby/messages", leader.Token, map[string]any{"id": "m1", "text": "七点出发"}, &msg); st != http.StatusOK {
		t.Fatalf("again: %d", st)
	}
	if st := e.call("POST", ws+"/channels/c1/messages", member.Token, map[string]any{"id": "m2", "text": "x"}, &refused); st != http.StatusForbidden || refused["permission"] != "send_messages" {
		t.Fatalf("a member in the notices: %d %v", st, refused)
	}
	if st := e.call("POST", ws+"/channels/lobby/messages", member.Token, map[string]any{"id": "m3",
		"files": []map[string]any{{"sha256": strings.Repeat("a", 64), "type": "audio/mp4", "size": 3, "name": "语音.m4a", "duration_ms": 3000}}}, &fail); st != http.StatusConflict || fail["error"] != "not_uploaded" {
		t.Fatalf("not uploaded: %d %v", st, fail)
	}

	// Reactions by URL-encoded emoji, then a change on the channel.
	if st := e.call("PUT", ws+"/channels/lobby/messages/m1/reactions/"+url.PathEscape("👍"), member.Token, nil, &msg); st != http.StatusOK {
		t.Fatalf("react: %d %v", st, msg)
	}
	if got := next("message_changed"); len(got["message"].(map[string]any)["reactions"].(map[string]any)["👍"].([]any)) != 1 {
		t.Fatalf("live reaction: %v", got)
	}
	if st := e.call("PUT", ws+"/channels/lobby/read", member.Token, map[string]any{"seq": 1}, nil); st != http.StatusNoContent {
		t.Fatalf("read: %d", st)
	}
	var page struct {
		Messages []map[string]any `json:"messages"`
		More     bool             `json:"more"`
	}
	if st := e.call("GET", ws+"/channels/lobby/messages?limit=10", member.Token, nil, &page); st != http.StatusOK || len(page.Messages) != 1 || page.More {
		t.Fatalf("messages: %d %+v", st, page)
	}
	if st := e.call("GET", ws+"/channels/lobby/messages?limit=500", member.Token, nil, &fail); st != http.StatusBadRequest {
		t.Fatalf("a page too big: %d", st)
	}

	// A direct message: both sides are told, and only they.
	var dm map[string]any
	if st := e.call("POST", ws+"/dms", leader.Token, map[string]any{"member": member.Member.ID}, &dm); st != http.StatusOK || dm["kind"] != "dm" || dm["member"] != member.Member.ID {
		t.Fatalf("dm: %d %v", st, dm)
	}
	next("channels_changed")
	if st := e.call("DELETE", ws+"/channels/lobby/messages/m1", member.Token, nil, &refused); st != http.StatusForbidden || refused["permission"] != "delete_messages" {
		t.Fatalf("a member deletes the leader's message: %d %v", st, refused)
	}
	if st := e.call("DELETE", ws+"/channels/lobby/messages/m1", leader.Token, nil, nil); st != http.StatusNoContent {
		t.Fatalf("delete: %d", st)
	}
	if got := next("message_changed"); got["message"].(map[string]any)["deleted"] != true || got["message"].(map[string]any)["text"] != nil {
		t.Fatalf("live delete: %v", got)
	}
}
