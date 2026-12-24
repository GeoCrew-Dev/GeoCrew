package main

import (
	"fmt"
	"math"
	"net/http"
	"time"
)

// v1StatsChecks cover statistics (v1 section 16) and when a row was made
// (8.2) in the workspace v1Checks made, on a layer of their own.
func (s *suite) v1StatsChecks() []check {
	type cell struct {
		Day    string   `json:"day"`
		Member string   `json:"member"`
		Layer  string   `json:"layer"`
		Value  any      `json:"value"`
		Rows   int      `json:"rows"`
		Metres *float64 `json:"metres"`
	}
	type stats struct {
		Cells      []cell `json:"cells"`
		Unmeasured int    `json:"unmeasured"`
		Values     int    `json:"values"`
	}
	layer := randomID()
	ask := func(token, query string) (stats, error) {
		var st stats
		r, err := s.c.do(http.MethodGet, v1Path(s.v1.ws, "/stats"+query), token, nil, nil)
		if err != nil {
			return st, err
		}
		if err := expect(r, http.StatusOK, ""); err != nil {
			return st, err
		}
		return st, r.json(&st)
	}
	ready := func() error {
		if s.v1 == nil || s.v1.member == "" {
			return skipped("没有建好 v1 的测试工作区")
		}
		if !s.v1.caps["stats"] {
			return skipped("服务端未声明能力 stats")
		}
		return nil
	}
	return []check{
		{section: "v1 §16", name: "统计按采集的那天、采的人、图层算条数和线长；改过、别人改过都不变，删了不算", v1: true, run: func() error {
			if err := ready(); err != nil {
				return err
			}
			r, err := s.c.do(http.MethodPost, v1Path(s.v1.ws, "/layers"), s.v1.leader, map[string]any{"id": layer, "name": "走过的路", "geometry_type": "LineString", "crs": "EPSG:4490",
				"fields": []map[string]any{{"id": "kind", "name": "类别", "type": "string"}, {"id": "more", "name": "其他", "type": "json"}}}, nil)
			if err != nil {
				return err
			}
			if r.status/100 != 2 {
				return expect(r, http.StatusCreated, "")
			}
			// Two days ago at 20:00 UTC: the day after in Beijing.
			at := time.Now().UTC().Truncate(24 * time.Hour).Add(-28 * time.Hour)
			push := func(token string, change map[string]any) error {
				change["id"], change["layer"] = randomID(), layer
				r, err := s.c.do(http.MethodPost, v1Path(s.v1.ws, "/rows"), token, map[string]any{"client_now": time.Now().UTC(), "changes": []any{change}}, nil)
				if err != nil {
					return err
				}
				var out struct {
					Results []struct {
						Status string `json:"status"`
						Seq    int64  `json:"seq"`
					} `json:"results"`
				}
				if err := r.json(&out); err != nil {
					return err
				}
				if len(out.Results) != 1 || out.Results[0].Status != "applied" {
					return fmt.Errorf("提交没有被收下：%s", clip(r.body))
				}
				return nil
			}
			field := func(v any, at time.Time) map[string]any { return map[string]any{"value": v, "edited_at": at} }
			way := map[string]any{"type": "LineString", "coordinates": [][]float64{{115.898, 40.004}, {115.902, 40.001}, {115.905, 40.003}}}
			kept, gone := randomID(), randomID()
			for _, x := range []struct{ row, kind string }{{kept, "山路"}, {gone, "公路"}} {
				if err := push(s.v1.member, map[string]any{"row": x.row, "base_seq": 0, "set": map[string]any{"geom": field(way, at), "kind": field(x.kind, at)}}); err != nil {
					return err
				}
			}
			const seen = int64(1) << 50 // as one who has pulled everything
			now := time.Now().UTC()
			if err := push(s.v1.leader, map[string]any{"row": kept, "base_seq": seen, "set": map[string]any{"geom": field(way, now), "kind": field("小路", now)}}); err != nil {
				return err
			}
			if err := push(s.v1.member, map[string]any{"row": gone, "base_seq": seen, "set": map[string]any{}, "delete": field(true, now)}); err != nil {
				return err
			}
			for _, x := range []struct {
				tz  string
				day time.Time
			}{{"", at}, {"&tz=Asia/Shanghai", at.Add(24 * time.Hour)}, {"&tz=%2B08:00", at.Add(24 * time.Hour)}} {
				st, err := ask(s.v1.member, "?layer="+layer+x.tz)
				if err != nil {
					return err
				}
				day := x.day.Format(time.DateOnly)
				if len(st.Cells) != 1 || st.Cells[0].Rows != 1 || st.Cells[0].Day != day || st.Cells[0].Member != s.v1.memberID || st.Cells[0].Layer != layer {
					return fmt.Errorf("应该只有 %s 组员采的一条（%s）：%+v", day, x.tz, st)
				}
				// 816.13 m on the ellipsoid (GeographicLib).
				if m := st.Cells[0].Metres; m == nil || math.Abs(*m-816.1) > 1 || st.Unmeasured != 0 {
					return fmt.Errorf("线长应该约 816.1 米：%+v", st)
				}
			}
			st, err := ask(s.v1.member, "?layer="+layer+"&field=kind")
			if err != nil {
				return err
			}
			if len(st.Cells) != 1 || st.Cells[0].Value != "小路" || st.Values != 1 {
				return fmt.Errorf("按字段分应该只有「小路」：%+v", st)
			}
			st, err = ask(s.v1.member, "?layer="+layer+"&from="+now.Format(time.DateOnly))
			if err != nil {
				return err
			}
			if len(st.Cells) != 0 {
				return fmt.Errorf("今天没有采：%+v", st)
			}
			return nil
		}},
		{section: "v1 §16", name: "统计：看不到的图层、没有的字段 404，写错的 400", v1: true, run: func() error {
			if err := ready(); err != nil {
				return err
			}
			for _, x := range []struct {
				query, code string
				status      int
			}{
				{"?layer=" + randomID(), "not_found", http.StatusNotFound},
				{"?layer=" + layer + "&field=nope", "not_found", http.StatusNotFound},
				{"?layer=" + layer + "&field=more", "invalid", http.StatusBadRequest},
				{"?field=kind", "invalid", http.StatusBadRequest},
				{"?tz=Mars/Base", "invalid", http.StatusBadRequest},
				{"?from=2026-02-30", "invalid", http.StatusBadRequest},
			} {
				r, err := s.c.do(http.MethodGet, v1Path(s.v1.ws, "/stats"+x.query), s.v1.member, nil, nil)
				if err != nil {
					return err
				}
				if err := expect(r, x.status, x.code); err != nil {
					return fmt.Errorf("%s：%w", x.query, err)
				}
			}
			return nil
		}},
	}
}
