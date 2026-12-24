package main

import (
	"encoding/base64"
	"fmt"
	"net/http"
	"net/url"
	"strings"
	"time"
)

// v1OGCChecks cover reading by desktop GIS (v1 section 17) in the workspace
// v1Checks made, on a layer of their own.
func (s *suite) v1OGCChecks() []check {
	type link struct{ Href, Rel, Type string }
	type page struct {
		Type           string
		NumberMatched  *int
		NumberReturned int
		Links          []link
		Features       []struct {
			ID         string
			Geometry   *struct{ Coordinates []float64 }
			Properties map[string]any
		}
	}
	const epsg = "http://www.opengis.net/def/crs/EPSG/0/"
	layer, first, second := randomID(), randomID(), randomID()
	items := "/ogc/collections/" + layer + "/items"
	made := map[string]struct{ ID, Token string }{} // by whose: member, leader
	read := func(who, path string, status int, code string, into any) (response, error) {
		// As QGIS sends it: basic authentication, any user name.
		basic := map[string]string{"Authorization": "Basic " + base64.StdEncoding.EncodeToString([]byte("qgis:"+made[who].Token))}
		r, err := s.c.do(http.MethodGet, strings.TrimPrefix(path, s.c.base), "", nil, basic)
		if err != nil {
			return r, err
		}
		if err := expect(r, status, code); err != nil {
			return r, fmt.Errorf("%s：%w", path, err)
		}
		if into == nil {
			return r, nil
		}
		return r, r.json(into)
	}
	ready := func() error {
		if s.v1 == nil || s.v1.member == "" {
			return skipped("没有建好 v1 的测试工作区")
		}
		if !s.v1.caps["ogc"] {
			return skipped("服务端未声明能力 ogc")
		}
		return nil
	}
	readable := func() error {
		if err := ready(); err != nil {
			return err
		}
		if made["member"].Token == "" {
			return skipped("没有建好只读令牌")
		}
		return nil
	}
	tokens := func() string { return v1Path(s.v1.ws, "/ogc-tokens") }
	return []check{
		{section: "v1 §17.1", name: "只读令牌：只给一次，自己看自己的、组长看全组的，和手机的令牌不通用", v1: true, run: func() error {
			if err := ready(); err != nil {
				return err
			}
			for who, token := range map[string]string{"member": s.v1.member, "leader": s.v1.leader} {
				r, err := s.c.do(http.MethodPost, tokens(), token, map[string]string{"name": "QGIS " + who}, nil)
				if err != nil {
					return err
				}
				if err := expect(r, http.StatusCreated, ""); err != nil {
					return err
				}
				var m struct{ ID, Token string }
				if err := r.json(&m); err != nil {
					return err
				}
				if m.ID == "" || m.Token == "" {
					return fmt.Errorf("没有 id 或 token：%s", clip(r.body))
				}
				made[who] = m
			}
			r, err := s.c.do(http.MethodPost, tokens(), s.v1.member, map[string]string{"name": " "}, nil)
			if err != nil {
				return err
			}
			if err := expect(r, http.StatusBadRequest, "invalid"); err != nil {
				return err
			}
			for token, want := range map[string]string{s.v1.member: made["member"].ID, s.v1.leader: made["member"].ID + made["leader"].ID} {
				r, err := s.c.do(http.MethodGet, tokens(), token, nil, nil)
				if err != nil {
					return err
				}
				if err := expect(r, http.StatusOK, ""); err != nil {
					return err
				}
				var list struct {
					Tokens []struct{ ID, Token string }
					Unread []string
				}
				if err := r.json(&list); err != nil {
					return err
				}
				if len(list.Tokens)*len(made["member"].ID) != len(want) || list.Unread == nil {
					return fmt.Errorf("列出来的不对：%s", clip(r.body))
				}
				for _, t := range list.Tokens {
					if !strings.Contains(want, t.ID) || t.Token != "" {
						return fmt.Errorf("列出了不该列的，或者又给了令牌：%s", clip(r.body))
					}
				}
			}
			if r, err = s.c.do(http.MethodGet, v1Path(s.v1.ws, "/access"), made["member"].Token, nil, nil); err != nil {
				return err
			}
			if err := expect(r, http.StatusUnauthorized, "unauthorized"); err != nil {
				return fmt.Errorf("只读令牌用在 /api/v1 下：%w", err)
			}
			for _, token := range []string{s.v1.member, ""} {
				if r, err = s.c.do(http.MethodGet, "/ogc", token, nil, nil); err != nil {
					return err
				}
				if err := expect(r, http.StatusUnauthorized, "unauthorized"); err != nil {
					return fmt.Errorf("手机的令牌、没有令牌用在 /ogc 下：%w", err)
				}
				if !strings.HasPrefix(r.header.Get("WWW-Authenticate"), "Basic") {
					return fmt.Errorf("401 没有带 WWW-Authenticate: Basic")
				}
			}
			// Typed from a phone's screen: in small letters, without the dashes, as a bearer token.
			if r, err = s.c.do(http.MethodGet, "/ogc", strings.ToLower(strings.ReplaceAll(made["member"].Token, "-", "")), nil, nil); err != nil {
				return err
			}
			return expect(r, http.StatusOK, "")
		}},
		{section: "v1 §17.4", name: "首页的链接都通，一致性类写全，图层列得出来，带范围和坐标系", v1: true, run: func() error {
			if err := readable(); err != nil {
				return err
			}
			r, err := s.c.do(http.MethodPost, v1Path(s.v1.ws, "/layers"), s.v1.leader, map[string]any{"id": layer, "name": "给 QGIS 的点", "geometry_type": "Point", "crs": "EPSG:4547",
				"fields": []map[string]any{{"id": "n", "name": "点名", "type": "string"}, {"id": "d", "name": "倾角", "type": "integer"}}}, nil)
			if err != nil {
				return err
			}
			if r.status/100 != 2 {
				return expect(r, http.StatusOK, "")
			}
			at := time.Now().UTC().Add(-time.Hour)
			for _, x := range []struct {
				token, row, name string
				dip              int
				north            float64
			}{{s.v1.leader, first, "A", 30, 3386734.415}, {s.v1.member, second, "B", 45, 3387734.415}} {
				field := func(v any) map[string]any { return map[string]any{"value": v, "edited_at": at} }
				r, err := s.c.do(http.MethodPost, v1Path(s.v1.ws, "/rows"), x.token, map[string]any{"client_now": time.Now().UTC(), "changes": []any{map[string]any{"id": randomID(), "layer": layer, "row": x.row, "base_seq": 0,
					"set": map[string]any{"n": field(x.name), "d": field(x.dip), "geom": field(map[string]any{"type": "Point", "coordinates": []float64{547950.585, x.north, 812.5}})}}}}, nil)
				if err != nil {
					return err
				}
				if err := expect(r, http.StatusOK, ""); err != nil {
					return err
				}
			}
			var landing struct{ Links []link }
			if _, err := read("member", "/ogc", http.StatusOK, "", &landing); err != nil {
				return err
			}
			rels := map[string]string{}
			for _, l := range landing.Links {
				rels[l.Rel] = l.Href
			}
			for _, rel := range []string{"self", "service-desc", "conformance", "data"} {
				if rels[rel] == "" {
					return fmt.Errorf("首页没有 %s 链接", rel)
				}
				u, err := url.Parse(rels[rel])
				if err != nil || !u.IsAbs() {
					return fmt.Errorf("%s 不是完整的地址：%s", rel, rels[rel])
				}
				if _, err := read("member", u.RequestURI(), http.StatusOK, "", nil); err != nil {
					return err
				}
			}
			var conf struct{ ConformsTo []string }
			if _, err := read("member", "/ogc/conformance", http.StatusOK, "", &conf); err != nil {
				return err
			}
			for _, c := range []string{"ogcapi-features-1/1.0/conf/core", "ogcapi-features-1/1.0/conf/geojson", "ogcapi-features-1/1.0/conf/oas30", "ogcapi-features-2/1.0/conf/crs"} {
				if !strings.Contains(strings.Join(conf.ConformsTo, " ")+" ", "http://www.opengis.net/spec/"+c+" ") {
					return fmt.Errorf("一致性类里没有 %s", c)
				}
			}
			var c struct {
				ID, Title, StorageCrs string
				CRS                   []string
				Extent                struct {
					Spatial struct{ Bbox [][]float64 }
				}
			}
			if _, err := read("member", "/ogc/collections/"+layer, http.StatusOK, "", &c); err != nil {
				return err
			}
			if c.Title != "给 QGIS 的点" || c.StorageCrs != epsg+"4547" || len(c.Extent.Spatial.Bbox) != 1 {
				return fmt.Errorf("集合不对：%+v", c)
			}
			// 30.6 and 30.609017 north (PROJ).
			if b := c.Extent.Spatial.Bbox[0]; len(b) != 4 || b[1] < 30.5999 || b[1] > 30.6001 || b[3] < 30.608 || b[3] > 30.610 || b[0] < 114.49 || b[2] > 114.51 {
				return fmt.Errorf("范围不对：%v", b)
			}
			return nil
		}},
		{section: "v1 §17.4", name: "要素：分页、按范围和字段筛选、坐标系和坐标顺序，不认识的参数 400", v1: true, run: func() error {
			if err := readable(); err != nil {
				return err
			}
			var p page
			if _, err := read("member", items+"?limit=1", http.StatusOK, "", &p); err != nil {
				return err
			}
			next := ""
			for _, l := range p.Links {
				if l.Rel == "next" {
					next = l.Href
				}
			}
			if p.Type != "FeatureCollection" || p.NumberReturned != 1 || len(p.Features) != 1 || p.NumberMatched == nil || *p.NumberMatched != 2 || next == "" {
				return fmt.Errorf("第一页不对：%+v", p)
			}
			u, err := url.Parse(next)
			if err != nil {
				return err
			}
			was := p.Features[0].ID
			p = page{}
			if _, err := read("member", u.RequestURI(), http.StatusOK, "", &p); err != nil {
				return err
			}
			if len(p.Features) != 1 || p.Features[0].ID == was {
				return fmt.Errorf("跟着 next 读到的不是另一个：%+v", p)
			}
			for q, want := range map[string]string{
				"bbox=114.4,30.605,114.6,30.7":                                                second,
				"bbox=30.605,114.4,30.7,114.6&bbox-crs=" + url.QueryEscape(epsg+"4326"):       second,
				"bbox=3386000,547000,3387000,548000&bbox-crs=" + url.QueryEscape(epsg+"4547"): first,
				url.QueryEscape("倾角") + "=30":                                                 first,
				url.QueryEscape("点名") + "=B&datetime=2020-01-01T00:00:00Z/..":                 second,
				url.QueryEscape("点名") + "=B&datetime=../2020-01-01T00:00:00Z":                 "",
			} {
				p = page{}
				if _, err := read("member", items+"?"+q, http.StatusOK, "", &p); err != nil {
					return err
				}
				if want == "" && len(p.Features) != 0 || want != "" && (len(p.Features) != 1 || p.Features[0].ID != want) {
					return fmt.Errorf("%s：%+v", q, p.Features)
				}
			}
			var f struct {
				Geometry   struct{ Coordinates []float64 }
				Properties map[string]any
			}
			for crs, want := range map[string][]float64{"": {114.5, 30.6, 812.5}, epsg + "4326": {30.6, 114.5, 812.5}, epsg + "4547": {3386734.415, 547950.585, 812.5}} {
				path, named := items+"/"+first, "http://www.opengis.net/def/crs/OGC/1.3/CRS84"
				if crs != "" {
					path, named = path+"?crs="+url.QueryEscape(crs), crs
				}
				f.Geometry.Coordinates = nil
				r, err := read("member", path, http.StatusOK, "", &f)
				if err != nil {
					return err
				}
				if got := r.header.Get("Content-Crs"); got != "<"+named+">" {
					return fmt.Errorf("Content-Crs 是 %q，应为 <%s>", got, named)
				}
				if len(f.Geometry.Coordinates) != 3 {
					return fmt.Errorf("坐标不对：%v", f.Geometry.Coordinates)
				}
				for i := range want {
					if d := f.Geometry.Coordinates[i] - want[i]; d > 1e-6 || d < -1e-6 {
						return fmt.Errorf("%s：%v，应为 %v", named, f.Geometry.Coordinates, want)
					}
				}
			}
			if f.Properties["点名"] != "A" || f.Properties["倾角"] != 30.0 || f.Properties["collected_at"] == nil || f.Properties["collected_by"] == nil {
				return fmt.Errorf("属性不对：%v", f.Properties)
			}
			for _, bad := range []string{"nope=1", "limit=0", "bbox=1,2,3", "datetime=yesterday", "crs=EPSG:4326", url.QueryEscape("倾角") + "=x"} {
				if _, err := read("member", items+"?"+bad, http.StatusBadRequest, "invalid", nil); err != nil {
					return err
				}
			}
			_, err = read("member", items+"/"+randomID(), http.StatusNotFound, "not_found", nil)
			return err
		}},
		{section: "v1 §17.3", name: "只给能导出的：keep_rows 不是 all 的只有自己采的，个数、范围、单个要素都不漏出别人的", v1: true, run: func() error {
			if err := readable(); err != nil {
				return err
			}
			limit := func(set map[string]any) error {
				r, err := s.c.do(http.MethodPut, v1Path(s.v1.ws, "/layers/"+layer+"/overrides/member"), s.v1.leader, set, nil)
				if err == nil && r.status/100 != 2 {
					err = expect(r, http.StatusOK, "")
				}
				return err
			}
			if err := limit(map[string]any{"keep_rows": "team"}); err != nil {
				return err
			}
			var p page
			if _, err := read("member", items, http.StatusOK, "", &p); err != nil {
				return err
			}
			if len(p.Features) != 1 || p.Features[0].ID != second || p.NumberMatched == nil || *p.NumberMatched != 1 {
				return fmt.Errorf("组员应该只有自己采的一个：%+v", p)
			}
			var c struct {
				Extent struct {
					Spatial struct{ Bbox [][]float64 }
				}
			}
			if _, err := read("member", "/ogc/collections/"+layer, http.StatusOK, "", &c); err != nil {
				return err
			}
			if b := c.Extent.Spatial.Bbox; len(b) != 1 || b[0][1] < 30.608 {
				return fmt.Errorf("范围漏出了别人的点：%v", b)
			}
			if _, err := read("member", items+"/"+first, http.StatusNotFound, "not_found", nil); err != nil {
				return err
			}
			p = page{}
			if _, err := read("leader", items, http.StatusOK, "", &p); err != nil {
				return err
			}
			if len(p.Features) != 2 {
				return fmt.Errorf("组长应该看到全部：%+v", p)
			}
			if err := limit(map[string]any{"view_layer": false}); err != nil {
				return err
			}
			if _, err := read("member", items, http.StatusNotFound, "not_found", nil); err != nil {
				return err
			}
			return limit(map[string]any{})
		}},
		{section: "v1 §17.1", name: "作废马上生效；别人的作废不了，组长可以", v1: true, run: func() error {
			if err := readable(); err != nil {
				return err
			}
			for _, x := range []struct {
				token, id string
				status    int
			}{{s.v1.member, made["leader"].ID, http.StatusNotFound}, {s.v1.leader, made["member"].ID, http.StatusNoContent}, {s.v1.leader, made["member"].ID, http.StatusNotFound}, {s.v1.leader, made["leader"].ID, http.StatusNoContent}} {
				r, err := s.c.do(http.MethodDelete, tokens()+"/"+x.id, x.token, nil, nil)
				if err != nil {
					return err
				}
				if err := expect(r, x.status, ""); err != nil {
					return err
				}
			}
			_, err := read("member", "/ogc/collections", http.StatusUnauthorized, "unauthorized", nil)
			return err
		}},
	}
}
