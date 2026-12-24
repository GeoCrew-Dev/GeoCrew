package api

import (
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"net/url"
	"slices"
	"strings"
	"testing"
	"time"
)

type ogcAnswer struct {
	status int
	header http.Header
	body   []byte
}

func (a ogcAnswer) into(t *testing.T, v any) {
	t.Helper()
	if err := json.Unmarshal(a.body, v); err != nil {
		t.Fatalf("%v: %s", err, a.body)
	}
}

// ask sends a GET to /ogc with whatever adjust puts in it.
func (e *env) ask(path string, adjust func(*http.Request)) ogcAnswer {
	e.t.Helper()
	if !strings.HasPrefix(path, "http") {
		path = e.srv.URL + path
	}
	req, err := http.NewRequest("GET", path, nil)
	if err != nil {
		e.t.Fatal(err)
	}
	adjust(req)
	resp, err := http.DefaultClient.Do(req)
	if err != nil {
		e.t.Fatal(err)
	}
	defer resp.Body.Close()
	b, _ := io.ReadAll(resp.Body)
	return ogcAnswer{resp.StatusCode, resp.Header, b}
}

type ogcPage struct {
	NumberMatched  *int
	NumberReturned int
	Links          []ogcLink
	Features       []struct {
		ID         string
		Geometry   *struct{ Coordinates json.RawMessage }
		Properties map[string]any
	}
}

func (p ogcPage) next() string {
	for _, l := range p.Links {
		if l.Rel == "next" {
			return l.Href
		}
	}
	return ""
}

func (p ogcPage) names() string {
	var out []string
	for _, f := range p.Features {
		out = append(out, fmt.Sprint(f.Properties["点名"]))
	}
	slices.Sort(out)
	return strings.Join(out, " ")
}

// Desktop GIS (protocol 17) over HTTP: tokens, who sees what, the pages,
// the filters and the coordinate systems.
func TestV1OGC(t *testing.T) {
	e := newEnv(t)
	var lead, member v1JoinedResp
	e.call("POST", "/api/v1/workspaces", "", map[string]string{"name": "西山", "nickname": "组长", "device": "a"}, &lead)
	e.call("POST", "/api/v1/join", "", map[string]string{"invite_code": lead.Workspace.InviteCode, "nickname": "小李", "device": "b"}, &member)
	ws := "/api/v1/workspaces/" + lead.Workspace.ID
	const points, table, old = "11111111-1111-4111-8111-111111111111", "22222222-2222-4222-8222-222222222222", "33333333-3333-4333-8333-333333333333"
	for _, l := range []map[string]any{
		{"id": points, "name": "地质点", "geometry_type": "Point", "crs": "EPSG:4547", "fields": []map[string]string{
			{"id": "f1", "name": "点名", "type": "string"}, {"id": "f2", "name": "倾角", "type": "integer"}, {"id": "f3", "name": "collected_by", "type": "string"}, {"id": "f4", "name": "其他", "type": "json"}}},
		{"id": table, "name": "样品", "geometry_type": "None", "crs": "EPSG:4490", "fields": []map[string]string{{"id": "f1", "name": "点名", "type": "string"}}},
		{"id": old, "name": "旧图", "geometry_type": "Point", "crs": "EPSG:27700", "fields": []map[string]string{}},
	} {
		if st := e.call("POST", ws+"/layers", lead.Token, l, nil); st != http.StatusOK {
			t.Fatalf("layer %v: %d", l["name"], st)
		}
	}
	day := time.Now().UTC().Truncate(24 * time.Hour).Add(-48 * time.Hour)
	n := 0
	push := func(token, layer string, at time.Time, set map[string]any) {
		t.Helper()
		n++
		fields := map[string]any{}
		for k, v := range set {
			fields[k] = map[string]any{"value": v, "edited_at": at.Format(time.RFC3339)}
		}
		var got struct {
			Results []struct{ Status, Message string }
		}
		e.call("POST", ws+"/rows", token, map[string]any{"client_now": time.Now().UTC().Format(time.RFC3339Nano), "changes": []map[string]any{
			{"id": fmt.Sprintf("44444444-4444-4444-8444-%012d", n), "layer": layer, "row": fmt.Sprintf("55555555-5555-4555-8555-%012d", n), "base_seq": 0, "set": fields}}}, &got)
		if len(got.Results) != 1 || got.Results[0].Status != "applied" {
			t.Fatalf("%v: %+v", set, got)
		}
	}
	at := func(x, y float64) map[string]any {
		return map[string]any{"type": "Point", "coordinates": []float64{x, y, 812.5}}
	}
	// 114.5, 30.6 and, a kilometre north of it, 114.5, 30.609.
	push(lead.Token, points, day, map[string]any{"f1": "L1", "f2": 30, "f3": "field's own", "geom": at(547950.585, 3386734.415)})
	push(member.Token, points, day.Add(time.Hour), map[string]any{"f1": "M1", "f2": 45, "geom": at(547950.585, 3387734.415)})
	push(member.Token, points, day.Add(26*time.Hour), map[string]any{"f1": "M2"})
	push(member.Token, points, day.Add(27*time.Hour), map[string]any{"f1": "wrong", "geom": at(3387734.415, 38547950.585)})
	push(member.Token, table, day, map[string]any{"f1": "S1"})

	var made struct{ ID, Name, Member, Token string }
	if st := e.call("POST", ws+"/ogc-tokens", member.Token, map[string]string{"name": "QGIS"}, &made); st != http.StatusCreated || len(made.Token) != 23 || made.Member != member.Member.ID {
		t.Fatalf("%d %+v", st, made)
	}
	var leads struct{ Token string }
	e.call("POST", ws+"/ogc-tokens", lead.Token, map[string]string{"name": "QGIS"}, &leads)
	var list struct {
		Tokens []map[string]any
		Unread []string
	}
	if st := e.call("GET", ws+"/ogc-tokens", member.Token, nil, &list); st != 200 || len(list.Tokens) != 1 || list.Tokens[0]["token"] != nil || !slices.Equal(list.Unread, []string{old}) {
		t.Errorf("%d %+v", st, list)
	}

	basic := func(token string) func(*http.Request) {
		return func(r *http.Request) { r.SetBasicAuth("anyone", token) }
	}
	me := basic(made.Token)
	for name, adjust := range map[string]func(*http.Request){
		"none": func(*http.Request) {}, "a phone's": basic(member.Token), "in the address": func(r *http.Request) { r.URL.RawQuery = "access_token=" + made.Token },
	} {
		if a := e.ask("/ogc/collections", adjust); a.status != 401 || !strings.HasPrefix(a.header.Get("WWW-Authenticate"), "Basic") {
			t.Errorf("token %s: %d %v", name, a.status, a.header)
		}
	}
	if st := e.call("GET", ws, made.Token, nil, nil); st != 401 {
		t.Errorf("a read-only token at the phone's door: %d", st)
	}
	if st := e.call("POST", "/ogc/collections/"+points+"/items", made.Token, map[string]any{}, nil); st != http.StatusMethodNotAllowed {
		t.Errorf("writing: %d", st)
	}
	bearer := e.ask("/ogc/", func(r *http.Request) {
		r.Header.Set("Authorization", "bearer "+strings.ToLower(made.Token))
		r.Header.Set("X-Forwarded-Proto", "https")
	})
	var landing struct {
		Title, Description string
		Links              []ogcLink
	}
	bearer.into(t, &landing)
	if landing.Title != "西山" || !strings.Contains(landing.Description, "旧图") || len(landing.Links) != 4 || !strings.HasPrefix(landing.Links[1].Href, "https://") || bearer.header.Get("Cache-Control") != "no-store" {
		t.Errorf("%+v %v", landing, bearer.header)
	}
	for _, l := range landing.Links {
		if a := e.ask(strings.Replace(l.Href, "https://", "http://", 1), me); a.status != 200 {
			t.Errorf("%s: %d %s", l.Rel, a.status, a.body)
		}
	}

	type collections struct {
		Collections []struct {
			ID, Title, StorageCrs string
			CRS                   []string
			Extent                struct {
				Spatial  struct{ Bbox [][]float64 }
				Temporal struct{ Interval [][]time.Time }
			}
		}
	}
	about := func(adjust func(*http.Request)) (string, []float64) {
		t.Helper()
		var c collections
		e.ask("/ogc/collections", adjust).into(t, &c)
		var titles []string
		var box []float64
		for _, x := range c.Collections {
			titles = append(titles, x.Title)
			if x.ID == points {
				if x.StorageCrs != "http://www.opengis.net/def/crs/EPSG/0/4547" || len(x.CRS) != 5 {
					t.Errorf("%+v", x)
				}
				if len(x.Extent.Spatial.Bbox) == 1 {
					box = x.Extent.Spatial.Bbox[0]
				}
			}
		}
		return strings.Join(titles, " "), box
	}
	if titles, box := about(me); titles != "地质点 样品" || len(box) != 4 || box[1] > 30.6001 || box[3] < 30.6089 || box[2]-box[0] > 0.001 {
		t.Errorf("%s %v", titles, box)
	}
	items := "/ogc/collections/" + points + "/items"
	page := func(adjust func(*http.Request), path string) ogcPage {
		t.Helper()
		a := e.ask(path, adjust)
		if a.status != 200 || a.header.Get("Content-Type") != "application/geo+json" {
			t.Fatalf("%s: %d %s", path, a.status, a.body)
		}
		var p ogcPage
		a.into(t, &p)
		if p.NumberReturned != len(p.Features) {
			t.Errorf("%s: %d returned, %d there", path, p.NumberReturned, len(p.Features))
		}
		return p
	}
	first := page(me, items+"?limit=3")
	if first.NumberMatched == nil || *first.NumberMatched != 4 || len(first.Features) != 3 || first.next() == "" {
		t.Fatalf("%+v", first)
	}
	if rest := page(me, first.next()); rest.next() != "" || rest.NumberMatched != nil || first.names()+"|"+rest.names() != "L1 M1 M2|wrong" {
		t.Errorf("%s then %s, next %q", first.names(), rest.names(), rest.next())
	}
	if f := first.Features[0]; f.Properties["collected_by"] != "field's own" || f.Properties["collected_by_2"] != "组长" || f.Properties["倾角"] != 30.0 ||
		!closeTo(f.Properties["collected_at"], day) || string(f.Geometry.Coordinates) != "[114.500000005,30.600000004,812.5]" {
		t.Errorf("%+v %s", f, f.Geometry.Coordinates)
	}
	if first.Features[2].Geometry != nil || first.Features[2].Properties["倾角"] != nil {
		t.Errorf("%+v", first.Features[2])
	}
	own := url.QueryEscape("http://www.opengis.net/def/crs/EPSG/0/4547")
	a := e.ask(items+"/"+first.Features[0].ID+"?crs="+own, me)
	if a.status != 200 || a.header.Get("Content-Crs") != "<http://www.opengis.net/def/crs/EPSG/0/4547>" || !strings.Contains(string(a.body), "[3386734.415,547950.585,812.5]") {
		t.Errorf("%d %v %s", a.status, a.header, a.body)
	}
	for q, want := range map[string]string{
		"bbox=114.4,30.605,114.6,30.7":                                   "M1",
		"bbox=3386000,547000,3387000,548000&bbox-crs=" + own:             "L1",
		url.QueryEscape("倾角") + "=45":                                    "M1",
		"collected_by_2=" + url.QueryEscape("小李") + "&limit=10":          "M1 M2 wrong",
		"datetime=" + day.Add(24*time.Hour).Format(time.RFC3339) + "/..": "M2 wrong",
	} {
		if p := page(me, items+"?"+q); p.names() != want || p.NumberMatched != nil {
			t.Errorf("%s: %s, want %s", q, p.names(), want)
		}
	}
	// A page that ends among rows left out does not say there is more when there is none that fits.
	if p := page(me, items+"?limit=1&"+url.QueryEscape("倾角")+"=30"); p.names() != "L1" || p.next() != "" {
		t.Errorf("%s, next %q", p.names(), p.next())
	}
	for path, want := range map[string]int{
		items + "?nope=1": 400, items + "?bbox=1": 400, items + "?crs=x": 400, items + "?%zz": 400, items + "/nope": 404, "/ogc/collections/nope/items": 404,
		"/ogc/collections/" + old: 404, "/ogc/collections/" + old + "/items": 404, "/ogc/collections?x=1": 400, "/ogc?f=html": 400, "/ogc?f=json": 200, "/ogc/collections/" + table + "/items": 200,
	} {
		if a := e.ask(path, me); a.status != want {
			t.Errorf("%s: %d %s", path, a.status, a.body)
		}
	}
	// What the documents say can be asked for.
	var api struct {
		OpenAPI string
		Paths   map[string]map[string]struct{ Parameters []struct{ Name string } }
	}
	e.ask("/ogc/api", me).into(t, &api)
	var names []string
	for _, p := range api.Paths["/collections/"+points+"/items"]["get"].Parameters {
		names = append(names, p.Name)
	}
	if !strings.HasPrefix(api.OpenAPI, "3.0") || strings.Join(names, " ") != "crs limit bbox bbox-crs datetime cursor f 点名 倾角 collected_by collected_by_2 collected_at" {
		t.Errorf("%s %v", api.OpenAPI, names)
	}
	var schema struct{ Properties map[string]map[string]any }
	e.ask("/ogc/collections/"+points+"/schema", me).into(t, &schema)
	if schema.Properties["倾角"]["type"] != "integer" || schema.Properties["geometry"]["$ref"] != "https://geojson.org/schema/Point.json" || len(schema.Properties) != 7 {
		t.Errorf("%+v", schema)
	}

	// Kept only for as long as one is in the team: one's own to take away. Nothing tells of the others'.
	if st := e.call("PUT", ws+"/layers/"+points+"/overrides/member", lead.Token, map[string]string{"keep_rows": "team"}, nil); st/100 != 2 {
		t.Fatalf("override: %d", st)
	}
	mine := page(me, items)
	if mine.names() != "M1 M2 wrong" || *mine.NumberMatched != 3 {
		t.Errorf("%s of %d", mine.names(), *mine.NumberMatched)
	}
	if _, box := about(me); len(box) != 4 || box[1] < 30.6089 {
		t.Errorf("the extent gives away where the leader was: %v", box)
	}
	if a := e.ask(items+"/"+first.Features[0].ID, me); a.status != 404 {
		t.Errorf("the leader's row by its id: %d", a.status)
	}
	if p := page(basic(leads.Token), items); p.names() != "L1 M1 M2 wrong" {
		t.Errorf("the leader reads %s", p.names())
	}
	if _, box := about(basic(leads.Token)); box[1] > 30.6001 {
		t.Errorf("the leader's extent: %v", box)
	}
	// Changed since: the extent goes along.
	push(member.Token, points, day, map[string]any{"f1": "M3", "geom": at(547950.585, 3396734.415)})
	if _, box := about(me); box[3] < 30.68 {
		t.Errorf("the extent stays as it was: %v", box)
	} else if box[1] < 30.6089 {
		t.Errorf("the extent gives away where the leader was, once it grew: %v", box)
	}

	if st := e.call("DELETE", ws+"/ogc-tokens/"+made.ID, member.Token, nil, nil); st != http.StatusNoContent {
		t.Errorf("ending it: %d", st)
	}
	if a := e.ask(items, me); a.status != 401 {
		t.Errorf("an ended token: %d", a.status)
	}
	if st := e.call("DELETE", ws+"/ogc-tokens/"+made.ID, member.Token, nil, nil); st != 404 {
		t.Errorf("ending it again: %d", st)
	}
}

// Once export_data is taken back, a token made before reads nothing.
func TestV1OGCWithoutExport(t *testing.T) {
	e := newEnv(t)
	var lead, member v1JoinedResp
	e.call("POST", "/api/v1/workspaces", "", map[string]string{"name": "西山", "nickname": "组长", "device": "a"}, &lead)
	e.call("POST", "/api/v1/join", "", map[string]string{"invite_code": lead.Workspace.InviteCode, "nickname": "小李", "device": "b"}, &member)
	ws := "/api/v1/workspaces/" + lead.Workspace.ID
	var made struct{ Token string }
	e.call("POST", ws+"/ogc-tokens", member.Token, map[string]string{"name": "QGIS"}, &made)
	var roles []struct {
		ID          string
		Version     int64
		Permissions map[string]any
	}
	e.call("GET", ws+"/roles", lead.Token, nil, &roles)
	roles[0].Permissions["export_data"] = false
	if st := e.call("PATCH", ws+"/roles/member", lead.Token, map[string]any{"permissions": roles[0].Permissions, "base_version": roles[0].Version}, nil); st != 200 {
		t.Fatalf("role: %d", st)
	}
	var refused v1Forbidden
	a := e.ask("/ogc/collections", func(r *http.Request) { r.SetBasicAuth("", made.Token) })
	a.into(t, &refused)
	if a.status != 403 || refused.Permission != "export_data" {
		t.Errorf("%d %s", a.status, a.body)
	}
	if st := e.call("POST", ws+"/ogc-tokens", member.Token, map[string]string{"name": "again"}, &refused); st != 403 || refused.Permission != "export_data" {
		t.Errorf("%d %+v", st, refused)
	}
	if st := e.call("GET", ws+"/ogc-tokens", member.Token, nil, nil); st != 200 {
		t.Errorf("listing, to end them: %d", st)
	}
}

// closeTo reports whether v is the time at. The server corrects a phone's
// times by how far its clock is off, which includes the request's own
// milliseconds on the way.
func closeTo(v any, at time.Time) bool {
	s, _ := v.(string)
	got, err := time.Parse(time.RFC3339, s)
	return err == nil && got.Sub(at).Abs() < 5*time.Second
}
