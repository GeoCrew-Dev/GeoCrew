package main

import (
	"encoding/json"
	"fmt"
	"net/http"
	"time"
)

type v1PushResult struct {
	ID        string            `json:"id"`
	Status    string            `json:"status"`
	Seq       int64             `json:"seq"`
	Conflicts []json.RawMessage `json:"conflicts"`
	Error     string            `json:"error"`
}

type v1Pulled struct {
	Layers []map[string]any `json:"layers"`
	Rows   []struct {
		ID         string                     `json:"id"`
		Conflicted bool                       `json:"conflicted"`
		Fields     map[string]json.RawMessage `json:"fields"`
	} `json:"rows"`
	Conflicts []struct {
		ID   string `json:"id"`
		Row  string `json:"row"`
		Kind string `json:"kind"`
	} `json:"conflicts"`
	Seq  int64 `json:"seq"`
	More *bool `json:"more"`
}

// v1RowChecks cover layers (v1 5.6, 7.3), push (8.1), pull (8.2) and
// conflicts (8.3) in the workspace v1Checks made.
func (s *suite) v1RowChecks() []check {
	layer, row := randomID(), randomID()
	var seq int64 // the pull position after the first push
	push := func(token string, change map[string]any, now time.Time) (v1PushResult, error) {
		r, err := s.c.do(http.MethodPost, v1Path(s.v1.ws, "/rows"), token, map[string]any{"client_now": now.Format(time.RFC3339), "changes": []any{change}}, nil)
		if err != nil {
			return v1PushResult{}, err
		}
		if err := expect(r, http.StatusOK, ""); err != nil {
			return v1PushResult{}, err
		}
		var out struct {
			Results []v1PushResult `json:"results"`
		}
		if err := r.json(&out); err != nil {
			return v1PushResult{}, err
		}
		if len(out.Results) != 1 {
			return v1PushResult{}, fmt.Errorf("一条修改应有一条结果：%s", clip(r.body))
		}
		return out.Results[0], nil
	}
	change := func(id string, base int64, value string, at time.Time) map[string]any {
		return map[string]any{"id": id, "layer": layer, "row": row, "base_seq": base,
			"set": map[string]any{"f1": map[string]any{"value": value, "edited_at": at.Format(time.RFC3339)}}}
	}
	pull := func(token string, since int64) (v1Pulled, error) {
		r, err := s.c.do(http.MethodGet, v1Path(s.v1.ws, fmt.Sprintf("/changes?since=%d", since)), token, nil, nil)
		if err != nil {
			return v1Pulled{}, err
		}
		if err := expect(r, http.StatusOK, ""); err != nil {
			return v1Pulled{}, err
		}
		var p v1Pulled
		if err := r.json(&p); err != nil {
			return p, err
		}
		if p.More == nil {
			return p, fmt.Errorf("拉取结果缺 more：%s", clip(r.body))
		}
		return p, nil
	}
	ready := func() error {
		if s.v1 == nil || s.v1.member == "" {
			return skipped("没有建好 v1 的测试工作区")
		}
		return nil
	}
	return []check{
		{section: "v1 §5.6", name: "建共享图层要 manage_layers；同一 id 重试返回原图层，结构不同返回 409 stale", v1: true, run: func() error {
			if err := ready(); err != nil {
				return err
			}
			body := map[string]any{"id": layer, "name": "野外点", "geometry_type": "Point", "crs": "EPSG:4490",
				"fields": []any{map[string]any{"id": "f1", "name": "点名", "type": "string"}}}
			r, err := s.c.do(http.MethodPost, v1Path(s.v1.ws, "/layers"), s.v1.member, body, nil)
			if err != nil {
				return err
			}
			if err := expect(r, http.StatusForbidden, "forbidden"); err != nil {
				return fmt.Errorf("组员建图层：%w", err)
			}
			for i := 0; i < 2; i++ {
				r, err := s.c.do(http.MethodPost, v1Path(s.v1.ws, "/layers"), s.v1.leader, body, nil)
				if err != nil {
					return err
				}
				if r.status != http.StatusOK && r.status != http.StatusCreated {
					return fmt.Errorf("组长建图层（第 %d 次）：HTTP %d %s", i+1, r.status, clip(r.body))
				}
				var l struct {
					SchemaVersion int64 `json:"schema_version"`
				}
				if err := r.json(&l); err != nil {
					return err
				}
				if l.SchemaVersion != 1 {
					return fmt.Errorf("新图层的 schema_version 为 %d，应为 1", l.SchemaVersion)
				}
			}
			body["geometry_type"] = "LineString"
			r, err = s.c.do(http.MethodPost, v1Path(s.v1.ws, "/layers"), s.v1.leader, body, nil)
			if err != nil {
				return err
			}
			return expect(r, http.StatusConflict, "stale")
		}},
		{section: "v1 §8.1", name: "提交新行得到 applied 和 seq，同一修改 ID 重试是 duplicate，组员拉取看得到", v1: true, run: func() error {
			if err := ready(); err != nil {
				return err
			}
			now := nowish()
			id := randomID()
			res, err := push(s.v1.leader, change(id, 0, "D001", now.Add(-time.Minute)), now)
			if err != nil {
				return err
			}
			if res.Status != "applied" || res.Seq < 1 || res.Conflicts == nil {
				return fmt.Errorf("结果应为 applied，带 seq 和 conflicts：%+v", res)
			}
			again, err := push(s.v1.leader, change(id, 0, "D001", now.Add(-time.Minute)), now)
			if err != nil {
				return err
			}
			if again.Status != "duplicate" || again.Seq != res.Seq {
				return fmt.Errorf("重试应为 duplicate，seq 为 %d：%+v", res.Seq, again)
			}
			p, err := pull(s.v1.member, 0)
			if err != nil {
				return err
			}
			for _, r := range p.Rows {
				if r.ID == row {
					seq = p.Seq
					return nil
				}
			}
			return fmt.Errorf("组员拉取不到刚提交的行 %s", row)
		}},
		{section: "v1 §6.4", name: "同一字段的并发修改：编辑时间晚的为准，落败的进冲突记录，选 lost 换回来", v1: true, run: func() error {
			if err := ready(); err != nil {
				return err
			}
			if seq == 0 {
				return skipped("上一项没能提交")
			}
			now := nowish()
			res, err := push(s.v1.member, change(randomID(), 0, "D009", now.Add(-time.Hour)), now)
			if err != nil {
				return err
			}
			if res.Status != "applied" || len(res.Conflicts) != 1 {
				return fmt.Errorf("更早的修改应 applied 并带一条冲突：%+v", res)
			}
			p, err := pull(s.v1.member, seq)
			if err != nil {
				return err
			}
			if len(p.Rows) != 1 || !p.Rows[0].Conflicted || len(p.Conflicts) != 1 || p.Conflicts[0].Kind != "value" {
				return fmt.Errorf("拉取应有一行标为有冲突，和一条 value 冲突：%+v", p)
			}
			var kept struct {
				Value string `json:"value"`
			}
			if err := json.Unmarshal(p.Rows[0].Fields["f1"], &kept); err != nil || kept.Value != "D001" {
				return fmt.Errorf("应保留编辑时间晚的 D001：%s", p.Rows[0].Fields["f1"])
			}
			r, err := s.c.do(http.MethodPost, v1Path(s.v1.ws, "/conflicts/"+p.Conflicts[0].ID+"/resolve"), s.v1.member, map[string]any{"choose": "lost"}, nil)
			if err != nil {
				return err
			}
			if err := expect(r, http.StatusOK, ""); err != nil {
				return fmt.Errorf("当事人处理冲突：%w", err)
			}
			p, err = pull(s.v1.member, p.Seq)
			if err != nil {
				return err
			}
			if len(p.Rows) != 1 || p.Rows[0].Conflicted || json.Unmarshal(p.Rows[0].Fields["f1"], &kept) != nil || kept.Value != "D009" {
				return fmt.Errorf("选 lost 后应换成 D009、不再有冲突：%+v", p)
			}
			return nil
		}},
		{section: "v1 §6.5", name: "别人改过的行删不掉：删除冲突记着谁删的、谁改的，改的人也能处理", v1: true, run: func() error {
			if err := ready(); err != nil {
				return err
			}
			if seq == 0 {
				return skipped("前面没能提交")
			}
			before, err := pull(s.v1.leader, 0)
			if err != nil {
				return err
			}
			now := nowish()
			if res, err := push(s.v1.member, change(randomID(), before.Seq, "D010", now), now); err != nil {
				return err
			} else if res.Status != "applied" {
				return fmt.Errorf("组员的修改没收下：%+v", res)
			}
			res, err := push(s.v1.leader, map[string]any{"id": randomID(), "layer": layer, "row": row, "base_seq": before.Seq,
				"delete": map[string]any{"value": true, "edited_at": now.Format(time.RFC3339)}}, now)
			if err != nil {
				return err
			}
			if res.Status != "applied" || len(res.Conflicts) != 1 {
				return fmt.Errorf("删除应 applied 并带一条冲突：%+v", res)
			}
			type side struct {
				Value *bool  `json:"value"`
				By    string `json:"by"`
			}
			var c struct {
				ID   string `json:"id"`
				Kind string `json:"kind"`
				Kept side   `json:"kept"`
				Lost side   `json:"lost"`
			}
			if err := json.Unmarshal(res.Conflicts[0], &c); err != nil {
				return err
			}
			if c.Kind != "delete_rejected" || c.Lost.Value == nil || !*c.Lost.Value || c.Kept.Value == nil || *c.Kept.Value || c.Kept.By == "" || c.Kept.By == c.Lost.By {
				return fmt.Errorf("应为 delete_rejected，lost 是删除，kept 是 false 和改的人：%s", res.Conflicts[0])
			}
			r, err := s.c.do(http.MethodPost, v1Path(s.v1.ws, "/conflicts/"+c.ID+"/resolve"), s.v1.member, map[string]any{"choose": "kept"}, nil)
			if err != nil {
				return err
			}
			if err := expect(r, http.StatusOK, ""); err != nil {
				return fmt.Errorf("改的人处理删除冲突：%w", err)
			}
			return nil
		}},
		{section: "v1 §7.3", name: "结构变更要 edit_schema，带 base_version；版本不对返回 409 stale", v1: true, run: func() error {
			if err := ready(); err != nil {
				return err
			}
			ops := map[string]any{"base_version": 1, "ops": []any{map[string]any{"op": "rename_field", "id": "f1", "name": "点号"}}}
			path := v1Path(s.v1.ws, "/layers/"+layer+"/schema")
			if r, err := s.c.do(http.MethodPost, path, s.v1.member, ops, nil); err != nil {
				return err
			} else if err := expect(r, http.StatusForbidden, "forbidden"); err != nil {
				return fmt.Errorf("组员改结构：%w", err)
			}
			r, err := s.c.do(http.MethodPost, path, s.v1.leader, ops, nil)
			if err != nil {
				return err
			}
			if err := expect(r, http.StatusOK, ""); err != nil {
				return fmt.Errorf("组长改结构：%w", err)
			}
			var l struct {
				SchemaVersion int64 `json:"schema_version"`
			}
			if err := r.json(&l); err != nil {
				return err
			}
			if l.SchemaVersion != 2 {
				return fmt.Errorf("改结构后 schema_version 为 %d，应为 2", l.SchemaVersion)
			}
			r, err = s.c.do(http.MethodPost, path, s.v1.leader, ops, nil)
			if err != nil {
				return err
			}
			return expect(r, http.StatusConflict, "stale")
		}},
		{section: "v1 §7.3", name: "只含 add_field 的请求不比对版本，重发不改结构；ID 定义不同返回 409 id_taken；重名返回 409 name_taken 带上已有的字段", v1: true, run: func() error {
			if err := ready(); err != nil {
				return err
			}
			path := v1Path(s.v1.ws, "/layers/"+layer+"/schema")
			add := func(base int, id, name, typ string) map[string]any {
				return map[string]any{"base_version": base, "ops": []any{map[string]any{"op": "add_field", "field": map[string]any{"id": id, "name": name, "type": typ}}}}
			}
			version := func(r response) (int64, error) {
				var l struct {
					SchemaVersion int64 `json:"schema_version"`
				}
				return l.SchemaVersion, r.json(&l)
			}
			// Made offline from version 1; the layer is at 2 by now.
			r, err := s.c.do(http.MethodPost, path, s.v1.leader, add(1, "f9", "岩性", "string"), nil)
			if err != nil {
				return err
			}
			if err := expect(r, http.StatusOK, ""); err != nil {
				return fmt.Errorf("只含 add_field、版本是旧的：%w", err)
			}
			v, err := version(r)
			if err != nil {
				return err
			}
			if r, err = s.c.do(http.MethodPost, path, s.v1.leader, add(1, "f9", "岩性", "string"), nil); err != nil {
				return err
			}
			if err := expect(r, http.StatusOK, ""); err != nil {
				return fmt.Errorf("重发同一个 add_field：%w", err)
			}
			if again, err := version(r); err != nil || again != v {
				return fmt.Errorf("重发后 schema_version 为 %d，应仍是 %d", again, v)
			}
			if r, err = s.c.do(http.MethodPost, path, s.v1.leader, add(int(v), "f9", "岩性", "integer"), nil); err != nil {
				return err
			}
			if err := expect(r, http.StatusConflict, "id_taken"); err != nil {
				return fmt.Errorf("同一 ID 定义不同：%w", err)
			}
			if r, err = s.c.do(http.MethodPost, path, s.v1.leader, add(int(v), "f10", " 岩性 ", "integer"), nil); err != nil {
				return err
			}
			if err := expect(r, http.StatusConflict, "name_taken"); err != nil {
				return fmt.Errorf("重名：%w", err)
			}
			var taken struct {
				Field struct {
					ID string `json:"id"`
				} `json:"field"`
			}
			if err := r.json(&taken); err != nil || taken.Field.ID != "f9" {
				return fmt.Errorf("name_taken 应带上已有的字段 f9：%s", clip(r.body))
			}
			return nil
		}},
		{section: "v1 §7.2", name: "整数、实数字段只收 JSON 数字：带引号的 \"12\" 被拒（invalid_value），12 被接受", v1: true, run: func() error {
			if err := ready(); err != nil {
				return err
			}
			numbers := randomID()
			body := map[string]any{"id": numbers, "name": "数字检查", "geometry_type": "Point", "crs": "EPSG:4490",
				"fields": []any{map[string]any{"id": "n", "name": "深度", "type": "integer"}, map[string]any{"id": "x", "name": "高程", "type": "real"}}}
			r, err := s.c.do(http.MethodPost, v1Path(s.v1.ws, "/layers"), s.v1.leader, body, nil)
			if err != nil {
				return err
			}
			if r.status != http.StatusOK && r.status != http.StatusCreated {
				return fmt.Errorf("建图层：HTTP %d %s", r.status, clip(r.body))
			}
			now := nowish()
			at := now.Add(-time.Minute).Format(time.RFC3339)
			for _, c := range []struct {
				field string
				value any
				ok    bool
			}{{"n", "12", false}, {"x", "1.5", false}, {"n", 12, true}, {"x", 1.5, true}} {
				res, err := push(s.v1.leader, map[string]any{"id": randomID(), "layer": numbers, "row": randomID(), "base_seq": 0,
					"set": map[string]any{c.field: map[string]any{"value": c.value, "edited_at": at}}}, now)
				if err != nil {
					return err
				}
				if c.ok && res.Status != "applied" {
					return fmt.Errorf("%s 写 %v 应被接受：%+v", c.field, c.value, res)
				}
				if !c.ok && (res.Status != "rejected" || res.Error != "invalid_value") {
					return fmt.Errorf("%s 写带引号的 %v 应被拒（invalid_value）：%+v", c.field, c.value, res)
				}
			}
			return nil
		}},
	}
}
