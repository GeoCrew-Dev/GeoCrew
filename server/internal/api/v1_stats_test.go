package api

import (
	"net/http"
	"net/url"
	"strings"
	"testing"
	"time"
)

// Statistics over HTTP (protocol 16): the JSON, the zones and the errors.
func TestV1Stats(t *testing.T) {
	e := newEnv(t)
	var leader v1JoinedResp
	e.call("POST", "/api/v1/workspaces", "", map[string]string{"name": "统计", "nickname": "组长", "device": "S24"}, &leader)
	ws, me := "/api/v1/workspaces/"+leader.Workspace.ID, leader.Member.ID
	const points, lines = "11111111-1111-4111-8111-111111111111", "22222222-2222-4222-8222-222222222222"
	for _, l := range []map[string]any{
		{"id": points, "name": "地质点", "geometry_type": "Point", "crs": "EPSG:4490", "fields": []map[string]string{{"id": "f1", "name": "岩性", "type": "string"}}},
		{"id": lines, "name": "轨迹", "geometry_type": "LineString", "crs": "EPSG:4490", "fields": []map[string]string{}},
	} {
		if st := e.call("POST", ws+"/layers", leader.Token, l, nil); st != http.StatusOK {
			t.Fatalf("layer: %d", st)
		}
	}
	// Eight in the evening of the day before yesterday in UTC: the next day in Beijing.
	at := time.Now().UTC().Truncate(24 * time.Hour).Add(-28 * time.Hour)
	day, next := at.Format(time.DateOnly), at.Add(24*time.Hour).Format(time.DateOnly)
	field := func(v any) map[string]any { return map[string]any{"value": v, "edited_at": at.Format(time.RFC3339)} }
	var pushed struct {
		Results []struct{ Status, Message string }
	}
	e.call("POST", ws+"/rows", leader.Token, map[string]any{"client_now": time.Now().UTC().Format(time.RFC3339), "changes": []map[string]any{
		{"id": "33333333-3333-4333-8333-333333333333", "layer": points, "row": "44444444-4444-4444-8444-444444444444", "base_seq": 0, "set": map[string]any{"f1": field("花岗岩 & <b>")}},
		{"id": "55555555-5555-4555-8555-555555555555", "layer": lines, "row": "66666666-6666-4666-8666-666666666666", "base_seq": 0,
			"set": map[string]any{"geom": field(map[string]any{"type": "LineString", "coordinates": [][]float64{{115.898, 40.004}, {115.902, 40.001}, {115.905, 40.003}}})}},
	}}, &pushed)
	for _, r := range pushed.Results {
		if r.Status != "applied" {
			t.Fatalf("push: %+v", r)
		}
	}
	type body struct {
		TZ         string           `json:"tz"`
		Cells      []map[string]any `json:"cells"`
		Unmeasured *int             `json:"unmeasured"`
		Values     *int             `json:"values"`
		Error      string           `json:"error"`
	}
	ask := func(query string) (int, body) {
		var b body
		return e.call("GET", ws+"/stats"+query, leader.Token, nil, &b), b
	}
	st, all := ask("")
	if st != 200 || len(all.Cells) != 2 || all.TZ != "+00:00" || all.Unmeasured == nil || *all.Unmeasured != 0 || all.Values != nil {
		t.Fatalf("%d %+v", st, all)
	}
	p, l := all.Cells[0], all.Cells[1]
	if p["day"] != day || p["member"] != me || p["layer"] != points || p["rows"] != 1.0 || p["metres"] != nil || l["metres"] != 816.1 {
		t.Fatalf("%v %v", p, l)
	}
	if _, has := p["value"]; has {
		t.Fatalf("a value nobody asked for: %v", p)
	}
	for _, tz := range []string{"Asia/Shanghai", "+08:00", url.QueryEscape("+08:00")} {
		if st, b := ask("?tz=" + tz); st != 200 || b.Cells[0]["day"] != next || !strings.Contains("Asia/Shanghai +08:00", b.TZ) {
			t.Errorf("%s: %d %+v", tz, st, b)
		}
	}
	if st, b := ask("?layer=" + points + "&field=f1"); st != 200 || len(b.Cells) != 1 || b.Cells[0]["value"] != "花岗岩 & <b>" || b.Values == nil || *b.Values != 1 {
		t.Errorf("by value: %d %+v", st, b)
	}
	if st, b := ask("?from=" + next); st != 200 || b.Cells == nil || len(b.Cells) != 0 {
		t.Errorf("after: %d %+v", st, b)
	}
	for query, want := range map[string]int{
		"?tz=Local": 400, "?tz=../etc/passwd": 400, "?tz=Mars/Base": 400, "?tz=%2B25:00": 400, "?from=yesterday": 400, "?to=2026-02-30": 400,
		"?field=f1": 400, "?layer=nope": 404, "?layer=" + points + "&field=nope": 404,
	} {
		if st, b := ask(query); st != want || b.Error == "" {
			t.Errorf("%s: %d %+v", query, st, b)
		}
	}
	// The row says when it was made too (8.2).
	var pull struct {
		Rows []struct {
			MadeAt time.Time `json:"made_at"`
		}
	}
	e.call("GET", ws+"/changes?since=0", leader.Token, nil, &pull)
	for _, r := range pull.Rows {
		if r.MadeAt.Sub(at).Abs() > 3*time.Second {
			t.Errorf("made at %v, want %v", r.MadeAt, at)
		}
	}
	if len(pull.Rows) != 2 {
		t.Errorf("%d rows", len(pull.Rows))
	}
}
