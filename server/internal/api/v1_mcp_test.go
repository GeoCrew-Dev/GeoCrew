package api

import (
	"encoding/json"
	"net/http"
	"strings"
	"testing"
	"time"
)

// The team's data for an AI tool (protocol 18): only with a link, only what
// its maker may take out, and nothing changed unless the leader lets it.
func TestV1MCP(t *testing.T) {
	e := newEnv(t)
	var leader, member v1JoinedResp
	e.call("POST", "/api/v1/workspaces", "", map[string]string{"name": "矿调一组", "nickname": "组长", "device": "S24"}, &leader)
	ws := "/api/v1/workspaces/" + leader.Workspace.ID
	e.call("POST", "/api/v1/join", "", map[string]string{"invite_code": leader.Workspace.InviteCode, "nickname": "小李", "device": "S24"}, &member)
	const points, walked, lines, areas, mine, hers = "11111111-1111-4111-8111-111111111111", "22222222-2222-4222-8222-222222222222", "77777777-7777-4777-8777-777777777777", "88888888-8888-4888-8888-888888888888", "44444444-4444-4444-8444-444444444444", "66666666-6666-4666-8666-666666666666"
	for _, l := range []map[string]any{
		{"id": points, "name": "地质点", "geometry_type": "Point", "crs": "EPSG:4547", "fields": []map[string]string{
			{"id": "f1", "name": "岩性", "type": "string"}, {"id": "f2", "name": "倾角", "type": "integer"}, {"id": "f3", "name": "Au", "type": "string"}, {"id": "f4", "name": "日期", "type": "date"}}},
		{"id": lines, "name": "断层", "geometry_type": "LineString", "crs": "EPSG:4547", "fields": []map[string]string{{"id": "f1", "name": "名称", "type": "string"}}},
		{"id": areas, "name": "矿权", "geometry_type": "Polygon", "crs": "EPSG:4490", "fields": []map[string]string{{"id": "f1", "name": "名称", "type": "string"}}},
		{"id": walked, "name": "化验", "geometry_type": "None", "crs": "EPSG:4490", "fields": []map[string]string{{"id": "f1", "name": "说明", "type": "string"}}},
	} {
		if st := e.call("POST", ws+"/layers", leader.Token, l, nil); st != http.StatusOK {
			t.Fatalf("layer: %d", st)
		}
	}
	// Eight in the evening the day before yesterday in UTC: the next day in Beijing.
	at := time.Now().UTC().Truncate(24 * time.Hour).Add(-28 * time.Hour)
	day, next := at.Format(time.DateOnly), at.Add(24*time.Hour).Format(time.DateOnly)
	field := func(v any) map[string]any { return map[string]any{"value": v, "edited_at": at.Format(time.RFC3339)} }
	push := func(token, layer, change, row string, set map[string]any) {
		t.Helper()
		var pushed struct {
			Results []struct{ Status, Message string }
		}
		e.call("POST", ws+"/rows", token, map[string]any{"client_now": time.Now().UTC().Format(time.RFC3339), "changes": []map[string]any{{"id": change, "layer": layer, "row": row, "base_seq": 0, "set": set}}}, &pushed)
		if len(pushed.Results) != 1 || pushed.Results[0].Status != "applied" {
			t.Fatalf("push: %+v", pushed)
		}
	}
	spot := func(x, y float64) map[string]any {
		return field(map[string]any{"type": "Point", "coordinates": []float64{x, y}})
	}
	// CGCS2000 / 3-degree Gauss-Krueger CM 114E: about 114.2, 30.7 and a kilometre east.
	push(leader.Token, points, "33333333-3333-4333-8333-333333333333", mine, map[string]any{"geom": spot(519160, 3397700), "f1": field("花岗岩"), "f2": field(75), "f3": field("<0.05"), "f4": field("2026-12-20")})
	at = at.Add(time.Hour)
	push(member.Token, points, "55555555-5555-4555-8555-555555555555", hers, map[string]any{"geom": spot(520160, 3397700), "f1": field("Gabbro 辉长岩"), "f2": field(30), "f3": field("1.25"), "f4": field("2026-12-22")})

	// 38 km of fault along the grid, past 114.2, 34.0 at 1320.5 m; and a licence round 114.05, 34.05.
	push(leader.Token, lines, "99999999-9999-4999-8999-999999999999", "7a777777-7777-4777-8777-777777777777", map[string]any{"geom": field(json.RawMessage(`{"type":"LineString","coordinates":[[500000,3765000],[538000,3765000]]}`))})
	push(leader.Token, areas, "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa", "8a888888-8888-4888-8888-888888888888", map[string]any{"geom": field(json.RawMessage(`{"type":"Polygon","coordinates":[[[114,34],[114.1,34],[114.1,34.1],[114,34.1],[114,34]]]}`))})

	var roles []v1RoleResp
	e.call("GET", ws+"/roles", leader.Token, nil, &roles)
	if st := e.call("PATCH", ws+"/roles/member", leader.Token, map[string]any{"base_version": roles[0].Version, "permissions": map[string]any{"edit_rows": "own", "keep_rows": "own"}}, nil); st != 200 {
		t.Fatalf("base role: %d", st)
	}
	if st := e.call("POST", ws+"/ai-links", member.Token, map[string]any{"name": "电脑"}, nil); st != 403 {
		t.Fatalf("a member without create_ai_links: %d", st)
	}
	var role v1RoleResp
	e.call("POST", ws+"/roles", leader.Token, map[string]any{"name": "能接 AI", "position": 5, "permissions": map[string]any{"create_ai_links": true, "export_data": true, "keep_rows": "own"}}, &role)
	if st := e.call("PATCH", ws+"/members/"+member.Member.ID, leader.Token, map[string]any{"roles": []string{role.ID}}, nil); st != 200 {
		t.Fatalf("roles: %d", st)
	}

	type made struct {
		Link        v1AILinkJSON `json:"link"`
		Token, Path string
	}
	link := func(token string, write bool) made {
		t.Helper()
		var m made
		if st := e.call("POST", ws+"/ai-links", token, map[string]any{"name": "办公室的电脑", "write": write}, &m); st != 201 || m.Path != ws+"/mcp" || m.Token == "" {
			t.Fatalf("link: %d %+v", st, m)
		}
		return m
	}
	all, other, own := link(leader.Token, false), link(leader.Token, false), link(member.Token, false)

	// ask calls a tool; the text is what the model reads, and the same as the structure.
	ask := func(token, tool string, args any) (map[string]any, string) {
		t.Helper()
		var out struct {
			Result struct {
				Content []struct{ Text string }
				Data    map[string]any `json:"structuredContent"`
				IsError bool
			}
			Error any
		}
		if st := e.call("POST", ws+"/mcp", token, map[string]any{"jsonrpc": "2.0", "id": 1, "method": "tools/call", "params": map[string]any{"name": tool, "arguments": args}}, &out); st != 200 || out.Error != nil || len(out.Result.Content) != 1 {
			t.Fatalf("%s: %d %+v", tool, st, out)
		}
		text := out.Result.Content[0].Text
		if out.Result.IsError {
			return nil, text
		}
		if out.Result.Data == nil || !json.Valid([]byte(text)) {
			t.Fatalf("%s: %s", tool, text)
		}
		return out.Result.Data, ""
	}
	ids := func(data map[string]any) string {
		var out []string
		for _, f := range data["features"].([]any) {
			out = append(out, f.(map[string]any)["id"].(string)[:1])
		}
		return strings.Join(out, "")
	}

	// Only a link's token opens it, and it opens nothing else.
	ping := map[string]any{"jsonrpc": "2.0", "id": 1, "method": "ping"}
	for _, bad := range []string{"", leader.Token, "x"} {
		if st := e.call("POST", ws+"/mcp", bad, ping, nil); st != 401 {
			t.Errorf("token %q: %d", bad, st)
		}
	}
	if st := e.call("GET", ws, all.Token, nil, nil); st != 401 {
		t.Errorf("a link reads the workspace: %d", st)
	}
	if st := e.call("GET", ws+"/mcp", all.Token, nil, nil); st != 405 {
		t.Errorf("GET: %d", st)
	}
	names := func(token string) string {
		var out struct {
			Result struct {
				Tools []struct {
					Name        string
					Annotations map[string]bool
				}
			}
		}
		e.call("POST", ws+"/mcp", token, map[string]any{"jsonrpc": "2.0", "id": 1, "method": "tools/list"}, &out)
		var s []string
		for _, x := range out.Result.Tools {
			if x.Annotations["readOnlyHint"] == (x.Name == "give_task") || x.Annotations["destructiveHint"] != (x.Name == "give_task") {
				t.Errorf("%s: %v", x.Name, x.Annotations)
			}
			s = append(s, x.Name)
		}
		return strings.Join(s, " ")
	}
	if got := names(all.Token); got != "list_layers find_features get_feature statistics list_tasks" {
		t.Errorf("tools: %s", got)
	}

	team, _ := ask(all.Token, "list_layers", nil)
	layers := team["layers"].([]any)
	if day, _ := team["today"].(string); !strings.HasPrefix(day, time.Now().UTC().Add(8*time.Hour).Format(time.DateOnly)) {
		t.Errorf("today: %v", team["today"])
	}
	if team["team"] != "矿调一组" || team["link_of"] != "组长" || len(team["members"].([]any)) != 2 || len(layers) != 4 || team["can_give_tasks"] != false {
		t.Errorf("team: %v", team)
	}
	if l := layers[0].(map[string]any); l["name"] != "地质点" || l["count"] != 2.0 || l["features"] != "all" || len(l["fields"].([]any)) != 4 {
		t.Errorf("layer: %v", l)
	}

	where := func(c ...any) []map[string]any {
		out := []map[string]any{}
		for i := 0; i < len(c); i += 3 {
			out = append(out, map[string]any{"field": c[i], "is": c[i+1], "value": c[i+2]})
		}
		return out
	}
	for name, x := range map[string]struct {
		args map[string]any
		want string
	}{
		"all":                      {map[string]any{}, "64"},
		"by id":                    {map[string]any{"layer": points}, "64"},
		"steep":                    {map[string]any{"where": where("倾角", ">", 60)}, "4"},
		"as text":                  {map[string]any{"where": where("倾角", ">=", "30", "倾角", "<", "75")}, "6"},
		"gold":                     {map[string]any{"where": where("Au", ">", 1)}, "6"},
		"below gold":               {map[string]any{"where": where("Au", "<", 1)}, ""}, // "<0.05" is no number
		"date":                     {map[string]any{"where": where("日期", ">", "2026-12-20")}, "6"},
		"rock":                     {map[string]any{"where": where("岩性", "=", "花岗岩")}, "4"},
		"not rock":                 {map[string]any{"where": where("岩性", "!=", "花岗岩")}, "6"},
		"contains":                 {map[string]any{"where": where("岩性", "contains", "gabbro")}, "6"},
		"text":                     {map[string]any{"text": "辉长"}, "6"},
		"person":                   {map[string]any{"person": "小李"}, "6"},
		"in Beijing":               {map[string]any{"from": next, "to": next}, "64"},
		"not that day":             {map[string]any{"to": day}, ""},
		"in UTC":                   {map[string]any{"to": day, "tz": "+00:00"}, "64"},
		"second page":              {map[string]any{"limit": 1, "offset": 1}, "4"},
		"past the end":             {map[string]any{"offset": 5}, ""},
		"near the first":           {map[string]any{"near": map[string]any{"lon": 114.2, "lat": 30.7, "metres": 600}}, "4"},
		"by the middle of a fault": {map[string]any{"layer": "断层", "near": map[string]any{"lon": 114.2, "lat": 34, "metres": 1330}}, "7"},
		"further from it":          {map[string]any{"layer": "断层", "near": map[string]any{"lon": 114.2, "lat": 34, "metres": 1310}}, ""},
		"in a licence":             {map[string]any{"layer": "矿权", "near": map[string]any{"lon": 114.05, "lat": 34.05, "metres": 1}}, "8"},
		"nearest first":            {map[string]any{"near": map[string]any{"lon": 114.22, "lat": 30.7, "metres": 5000}}, "64"},
	} {
		if _, ok := x.args["layer"]; !ok {
			x.args["layer"] = "地质点"
		}
		data, wrong := ask(all.Token, "find_features", x.args)
		if wrong != "" || ids(data) != x.want || data["limited"] != nil {
			t.Errorf("%s: %q %v", name, wrong, data)
		}
	}
	for name, x := range map[string]struct {
		tool string
		args map[string]any
		says string
	}{
		"no such layer":  {"find_features", map[string]any{"layer": "岩脉"}, "地质点"},
		"no such field":  {"find_features", map[string]any{"layer": "地质点", "where": where("品位", ">", 1)}, "倾角"},
		"nobody":         {"find_features", map[string]any{"layer": "地质点", "person": "老王"}, "小李"},
		"no number":      {"find_features", map[string]any{"layer": "地质点", "where": where("倾角", ">", "陡")}, "number"},
		"near a table":   {"find_features", map[string]any{"layer": "化验", "near": map[string]any{"lon": 1, "lat": 1, "metres": 1}}, "no places"},
		"no feature":     {"get_feature", map[string]any{"id": "nope"}, "not found"},
		"a bad day":      {"statistics", map[string]any{"from": "yesterday"}, "days"},
		"value of what":  {"statistics", map[string]any{"by": []string{"value"}}, "by is"},
		"field of what":  {"statistics", map[string]any{"field": "岩性"}, "layer"},
		"a strange kind": {"list_tasks", map[string]any{"state": "late"}, "state is"},
	} {
		if data, wrong := ask(other.Token, x.tool, x.args); !strings.Contains(wrong, x.says) {
			t.Errorf("%s: %q %v", name, wrong, data)
		}
	}

	one, _ := ask(all.Token, "get_feature", map[string]any{"id": mine})
	if one["layer"] != "地质点" || one["by"] != "组长" || one["crs"] != "EPSG:4547" || one["review"] != nil || len(one["files"].([]any)) != 0 || one["values"].(map[string]any)["岩性"] != "花岗岩" {
		t.Errorf("one: %v", one)
	}
	if lon, _ := one["lon"].(float64); lon < 114.19 || lon > 114.21 {
		t.Errorf("lon: %v", one["lon"])
	}

	in, _ := ask(all.Token, "find_features", map[string]any{"layer": "矿权", "near": map[string]any{"lon": 114.05, "lat": 34.05, "metres": 1}})
	if f := in["features"].([]any)[0].(map[string]any); f["metres"] != 0.0 || f["lon"] != 114.0 {
		t.Errorf("standing in an area: %v", f)
	}

	stats, _ := ask(all.Token, "statistics", map[string]any{"layer": "地质点", "field": "岩性"})
	if groups := stats["groups"].([]any); stats["total"] != 2.0 || len(groups) != 2 || groups[0].(map[string]any)["count"] != 1.0 {
		t.Errorf("by rock: %v", stats)
	}
	stats, _ = ask(all.Token, "statistics", map[string]any{"layer": "地质点", "by": []string{"day"}})
	if groups := stats["groups"].([]any); len(groups) != 1 || groups[0].(map[string]any)["day"] != next || groups[0].(map[string]any)["count"] != 2.0 {
		t.Errorf("by day: %v", stats)
	}

	// The member may keep only their own: the rest is not given, and that is said.
	data, _ := ask(own.Token, "find_features", map[string]any{"layer": "地质点"})
	if ids(data) != "6" || data["matched"] != 1.0 || data["limited"] == nil {
		t.Errorf("theirs: %v", data)
	}
	if data, wrong := ask(own.Token, "get_feature", map[string]any{"id": mine}); !strings.Contains(wrong, "not given") {
		t.Errorf("another's feature: %q %v", wrong, data)
	}
	if data, wrong := ask(own.Token, "statistics", map[string]any{"layer": "地质点", "field": "岩性"}); wrong == "" {
		t.Errorf("values of others: %v", data)
	}
	if data, _ := ask(own.Token, "statistics", nil); data["total"] != 4.0 {
		t.Errorf("counts are of what they see: %v", data)
	}
	// Once they see only their own, nothing they see is kept from them.
	if st := e.call("PUT", ws+"/layers/"+points+"/overrides/member", leader.Token, map[string]any{"view_rows": "own"}, nil); st != 200 && st != 204 {
		t.Fatalf("override: %d", st)
	}
	if data, wrong := ask(own.Token, "statistics", map[string]any{"layer": "地质点", "field": "岩性"}); wrong != "" || data["total"] != 1.0 {
		t.Errorf("values of all they see: %q %v", wrong, data)
	}
	if data, _ := ask(own.Token, "find_features", map[string]any{"layer": "地质点"}); ids(data) != "6" || data["limited"] != nil {
		t.Errorf("all they see: %v", data)
	}
	e.call("PUT", ws+"/layers/"+points+"/overrides/member", leader.Token, map[string]any{}, nil)

	// Writing: off for the team, then for a link made to read, then on.
	if st := e.call("POST", ws+"/ai-links", leader.Token, map[string]any{"name": "能派", "write": true}, nil); st != 409 {
		t.Errorf("writing before the leader said so: %d", st)
	}
	if st := e.call("PUT", ws+"/ai-links/write", member.Token, map[string]any{"on": true}, nil); st != 403 {
		t.Errorf("a member turns it on: %d", st)
	}
	if st := e.call("PUT", ws+"/ai-links/write", leader.Token, map[string]any{"on": true}, nil); st != 200 {
		t.Fatalf("turn on: %d", st)
	}
	pen, weak := link(leader.Token, true), link(member.Token, true)
	if strings.Contains(names(all.Token), "give_task") || !strings.Contains(names(pen.Token), "give_task") {
		t.Error("the tools of a link that reads, or of one that writes")
	}
	due := time.Now().Add(5 * 24 * time.Hour).UTC()
	task := map[string]any{"text": "补采一块标本", "to": []string{"小李"}, "feature": mine, "due": due.Format(time.DateOnly)}
	if data, wrong := ask(weak.Token, "give_task", task); !strings.Contains(wrong, "assign_tasks") {
		t.Errorf("without assign_tasks: %q %v", wrong, data)
	}
	given, wrong := ask(pen.Token, "give_task", task)
	if wrong != "" || given["given_before"] != false {
		t.Fatalf("give: %q %v", wrong, given)
	}
	first := given["task"].(map[string]any)
	if first["by"] != "组长" || first["due"] != due.Format(time.DateOnly)+"T15:59:00Z" || first["feature"] != mine {
		t.Errorf("task: %v", first)
	}
	if again, _ := ask(pen.Token, "give_task", task); again["given_before"] != true || again["task"].(map[string]any)["id"] != first["id"] {
		t.Errorf("again: %v", again)
	}
	// Called off, then given after all: that is a new task, and the people hear of it.
	for i := range 2 {
		id := first["id"].(string)
		if st := e.call("PATCH", ws+"/tasks/"+id, leader.Token, map[string]any{"cancelled": true, "base_version": 1}, nil); st != 200 {
			t.Fatalf("cancel: %d", st)
		}
		after, wrong := ask(pen.Token, "give_task", task)
		if wrong != "" || after["given_before"] != false {
			t.Fatalf("given after it was cancelled, %d: %q %v", i, wrong, after)
		}
		if first = after["task"].(map[string]any); first["id"] == id || first["cancelled_at"] != nil {
			t.Errorf("the task given after one was cancelled: %v", first)
		}
		if again, _ := ask(pen.Token, "give_task", task); again["given_before"] != true || again["task"].(map[string]any)["id"] != first["id"] {
			t.Errorf("the new one again: %v", again)
		}
	}
	task["due"] = time.Now().Add(-48 * time.Hour).Format(time.DateOnly)
	if data, wrong := ask(pen.Token, "give_task", task); !strings.Contains(wrong, "in the past") || !strings.Contains(wrong, time.Now().UTC().Add(8*time.Hour).Format(time.DateOnly)) {
		t.Errorf("due before now: %q %v", wrong, data)
	}
	task["due"] = time.Now().UTC().Add(8 * time.Hour).Format(time.DateOnly)
	if data, wrong := ask(pen.Token, "give_task", task); wrong != "" {
		t.Errorf("due by the end of today: %q %v", wrong, data)
	}
	for _, bad := range []map[string]any{{"text": "去", "to": []string{"小李"}}, {"text": "", "to": []string{"小李"}, "lon": 1, "lat": 1}, {"text": "去", "to": []string{}, "lon": 1, "lat": 1}, {"text": "去", "to": []string{"小李"}, "lon": 1, "lat": 100}, {"text": "去", "to": []string{"老王"}, "lon": 1, "lat": 1}} {
		if data, wrong := ask(pen.Token, "give_task", bad); wrong == "" || strings.Contains(wrong, "try again later") {
			t.Errorf("%v: %q %v", bad, wrong, data)
		}
	}
	for args, want := range map[string]float64{`{}`: 2, `{"all":true}`: 4, `{"person":"小李","state":"sent"}`: 2, `{"person":"组长"}`: 0, `{"state":"done"}`: 0} {
		if data, _ := ask(own.Token, "list_tasks", json.RawMessage(args)); data["matched"] != want {
			t.Errorf("tasks %s: %v", args, data)
		}
	}
	var log []struct{ Action, Target string }
	e.call("GET", ws+"/audit", leader.Token, nil, &log)
	if len(log) < 2 || log[0].Action != "ai_task" || log[1].Action != "ai_task" || log[1].Target != first["id"] {
		t.Errorf("audit: %+v", log)
	}
	e.call("PUT", ws+"/ai-links/write", leader.Token, map[string]any{"on": false}, nil)
	if strings.Contains(names(pen.Token), "give_task") {
		t.Error("it still writes once the leader turned it off")
	}

	busy := 0
	for range 70 {
		if e.call("POST", ws+"/mcp", other.Token, ping, nil) == http.StatusTooManyRequests {
			busy++
		}
	}
	if busy < 10 {
		t.Errorf("an AI tool that asks without end is let: %d", busy)
	}

	// Ended is ended; and a maker who may not make links any more has none that works.
	var mineOnly struct{ Links []v1AILinkJSON }
	if e.call("GET", ws+"/ai-links", member.Token, nil, &mineOnly); len(mineOnly.Links) != 2 {
		t.Errorf("their own links: %+v", mineOnly)
	}
	if st := e.call("DELETE", ws+"/ai-links/"+all.Link.ID, member.Token, nil, nil); st != 404 {
		t.Errorf("another's link: %d", st)
	}
	if st := e.call("DELETE", ws+"/ai-links/"+all.Link.ID, leader.Token, nil, nil); st != 204 {
		t.Errorf("end: %d", st)
	}
	if st := e.call("POST", ws+"/mcp", all.Token, ping, nil); st != 401 {
		t.Errorf("an ended link: %d", st)
	}
	e.call("PATCH", ws+"/members/"+member.Member.ID, leader.Token, map[string]any{"roles": []string{}}, nil)
	if st := e.call("POST", ws+"/mcp", own.Token, ping, nil); st != 403 {
		t.Errorf("its maker may not any more: %d", st)
	}
}
