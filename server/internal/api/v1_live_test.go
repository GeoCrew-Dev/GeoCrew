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

// The v1 realtime channel (protocol 10): hello, presence, positions, change
// reminders, access changes, and closing with 4401 once a member is removed.
func TestV1Realtime(t *testing.T) {
	e := newEnv(t)
	var leader, member v1JoinedResp
	e.call("POST", "/api/v1/workspaces", "", map[string]string{"name": "实时", "nickname": "组长", "device": "S24"}, &leader)
	e.call("POST", "/api/v1/join", "", map[string]string{"invite_code": leader.Workspace.InviteCode, "nickname": "甲", "device": "p"}, &member)
	ws := "/api/v1/workspaces/" + leader.Workspace.ID
	url := "ws" + strings.TrimPrefix(e.srv.URL, "http") + ws + "/ws"
	ctx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
	defer cancel()

	if _, _, err := websocket.Dial(ctx, url+"?access_token=wrong", nil); err == nil {
		t.Fatal("a wrong token connected")
	}
	lc, _, err := websocket.Dial(ctx, url, &websocket.DialOptions{HTTPHeader: http.Header{"Authorization": {"Bearer " + leader.Token}}})
	if err != nil {
		t.Fatal(err)
	}
	defer lc.CloseNow()
	// next reads messages until one of type typ comes.
	next := func(c *websocket.Conn, typ string) map[string]any {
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
		}
	}
	hello := next(lc, "hello")
	if hello["member"] != leader.Member.ID || hello["seq"] != float64(0) || hello["access_version"] == nil {
		t.Fatalf("hello: %v", hello)
	}
	if online, _ := hello["online"].([]any); len(online) != 1 || online[0] != leader.Member.ID {
		t.Fatalf("online at hello: %v", hello["online"])
	}

	// A member connects with the token in the query, as a browser would: the leader sees them come online.
	mc, _, err := websocket.Dial(ctx, url+"?access_token="+member.Token, nil)
	if err != nil {
		t.Fatal(err)
	}
	defer mc.CloseNow()
	next(mc, "hello")
	if p := next(lc, "presence"); p["member"] != member.Member.ID || p["online"] != true {
		t.Fatalf("presence: %v", p)
	}
	// Someone new joins: the team is told to read the members again.
	e.call("POST", "/api/v1/join", "", map[string]string{"invite_code": leader.Workspace.InviteCode, "nickname": "乙", "device": "q"}, nil)
	next(lc, "members_changed")

	// The member's position reaches the leader, on the server's clock and with the member said.
	now := time.Now().UTC()
	pos, _ := json.Marshal(map[string]any{"type": "position", "lon": 114.3, "lat": 30.6, "accuracy": 4.5, "at": now.Add(-time.Hour), "client_now": now.Add(-time.Hour)})
	if err := mc.Write(ctx, websocket.MessageText, pos); err != nil {
		t.Fatal(err)
	}
	if p := next(lc, "position"); p["member"] != member.Member.ID || p["lon"] != 114.3 || p["accuracy"] != 4.5 {
		t.Fatalf("position: %v", p)
	} else if at, _ := time.Parse(time.RFC3339Nano, p["at"].(string)); time.Since(at) > time.Minute {
		t.Fatalf("the position's time stayed on the phone's clock: %v", p["at"])
	}

	// A new layer: everyone is reminded to pull.
	layer := map[string]any{"id": v1LayerID, "name": "野外点", "geometry_type": "Point", "crs": "EPSG:4490", "fields": []any{}}
	e.call("POST", ws+"/layers", leader.Token, layer, nil)
	if c := next(mc, "changes"); c["seq"].(float64) < 1 {
		t.Fatalf("changes: %v", c)
	}

	// The base role loses view_locations: the member is told their access changed.
	var roles []v1RoleResp
	e.call("GET", ws+"/roles", leader.Token, nil, &roles)
	for _, r := range roles {
		if r.ID == "member" {
			perms := map[string]any{"send_messages": true, "edit_rows": "all", "delete_rows": "all"}
			if c := e.call("PATCH", ws+"/roles/member", leader.Token, map[string]any{"permissions": perms, "base_version": r.Version}, nil); c != 200 {
				t.Fatalf("change the base role: %d", c)
			}
		}
	}
	next(mc, "members_changed")
	next(mc, "access_changed")

	// Removed: the member's connection closes with 4401, not to reconnect.
	if c := e.call("DELETE", ws+"/members/"+member.Member.ID, leader.Token, nil, nil); c != 204 && c != 200 {
		t.Fatalf("remove: %d", c)
	}
	for {
		if _, _, err := mc.Read(ctx); err != nil {
			if websocket.CloseStatus(err) != 4401 {
				t.Fatalf("closed with %v", err)
			}
			break
		}
	}
	if p := next(lc, "presence"); p["member"] != member.Member.ID || p["online"] != false {
		t.Fatalf("presence after removal: %v", p)
	}
}

// A code that signs someone in as a member, and each device it or a browser's
// login adds, is told to that member's other devices, and to nobody else
// (protocol 5.3, 10.2, 12.1).
func TestV1NewDevicesAreTold(t *testing.T) {
	e := newEnv(t)
	var leader, member, second v1JoinedResp
	e.call("POST", "/api/v1/workspaces", "", map[string]string{"name": "实时", "nickname": "组长", "device": "S24"}, &leader)
	e.call("POST", "/api/v1/join", "", map[string]string{"invite_code": leader.Workspace.InviteCode, "nickname": "甲", "device": "旧手机"}, &member)
	ws := "/api/v1/workspaces/" + leader.Workspace.ID
	ctx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
	defer cancel()
	connect := func(token string) *websocket.Conn {
		t.Helper()
		c, _, err := websocket.Dial(ctx, "ws"+strings.TrimPrefix(e.srv.URL, "http")+ws+"/ws?access_token="+token, nil)
		if err != nil {
			t.Fatal(err)
		}
		t.Cleanup(func() { c.CloseNow() })
		return c
	}
	// Everything up to and with the first message of type typ.
	until := func(c *websocket.Conn, typ string) (all []map[string]any) {
		t.Helper()
		for {
			_, data, err := c.Read(ctx)
			if err != nil {
				t.Fatalf("waiting for %s: %v", typ, err)
			}
			var m map[string]any
			_ = json.Unmarshal(data, &m)
			if all = append(all, m); m["type"] == typ {
				return all
			}
		}
	}
	lc, mc := connect(leader.Token), connect(member.Token)
	until(lc, "hello")
	if h := until(mc, "hello"); h[0]["last_device"] != nil {
		t.Errorf("one device, and told of another: %v", h[0])
	}
	var code struct{ Code string }
	if st := e.call("POST", ws+"/members/"+member.Member.ID+"/transfer-code", leader.Token, nil, &code); st != 201 {
		t.Fatalf("code: %d", st)
	}
	told := until(mc, "transfer_code")
	if m := told[len(told)-1]; m["by"] != leader.Member.ID || m["expires_at"] == nil || strings.Contains(strings.ToUpper(string(mustMarshal(m))), code.Code) {
		t.Errorf("%v", m)
	}
	e.call("POST", "/api/v1/join", "", map[string]string{"transfer_code": code.Code, "device": "新手机"}, &second)
	told = until(mc, "device_added")
	m := told[len(told)-1]
	added, _ := m["device"].(map[string]any)
	if m["via"] != "transfer_code" || added["device"] != "新手机" || added["id"] == nil {
		t.Errorf("%v", m)
	}
	// One that was not connected learns of it on connecting; the new one, of the old.
	for token, want := range map[string]string{member.Token: "新手机", second.Token: "旧手机"} {
		h := until(connect(token), "hello")[0]
		if d, _ := h["last_device"].(map[string]any); d["device"] != want {
			t.Errorf("last_device %v, want %s", h["last_device"], want)
		}
	}
	// Whoever issued it for themselves is not told by the phone they hold, but the other one is.
	sc := connect(second.Token)
	until(sc, "hello")
	e.call("POST", ws+"/members/"+member.Member.ID+"/transfer-code", member.Token, nil, &code)
	until(sc, "transfer_code")
	e.call("PATCH", ws, leader.Token, map[string]string{"name": "改名"}, nil)
	for who, c := range map[string]*websocket.Conn{"the phone that asked": mc, "the leader": lc} {
		for _, m := range until(c, "workspace_changed") {
			if m["type"] == "transfer_code" || m["type"] == "device_added" {
				t.Errorf("%s is told %v", who, m)
			}
		}
	}
}

func mustMarshal(v any) []byte {
	b, _ := json.Marshal(v)
	return b
}
