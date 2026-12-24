package main

import (
	"fmt"
	"net/http"
	"time"
)

// v1ReviewChecks cover reviews (v1 section 15) in the workspace v1Checks
// made, on a layer of their own.
func (s *suite) v1ReviewChecks() []check {
	layer, row := randomID(), randomID()
	made := false
	do := func(method, path, token string, body any, status int, code string, into any) error {
		r, err := s.c.do(method, v1Path(s.v1.ws, path), token, body, nil)
		if err != nil {
			return err
		}
		if err := expect(r, status, code); err != nil {
			return err
		}
		if into == nil {
			return nil
		}
		return r.json(into)
	}
	// push has the member set the row's name, from the seq base, and gives the seq the server is at.
	push := func(base int64, name string) (int64, error) {
		now := nowish()
		var out struct {
			Seq     int64 `json:"seq"`
			Results []struct {
				Status string `json:"status"`
			} `json:"results"`
		}
		err := do(http.MethodPost, "/rows", s.v1.member, map[string]any{"client_now": now.Format(time.RFC3339), "changes": []any{map[string]any{
			"id": randomID(), "layer": layer, "row": row, "base_seq": base, "set": map[string]any{"f1": map[string]any{"value": name, "edited_at": now.Format(time.RFC3339)}}}}},
			http.StatusOK, "", &out)
		if err == nil && (len(out.Results) != 1 || out.Results[0].Status != "applied") {
			err = fmt.Errorf("提交没有被收下：%+v", out)
		}
		return out.Seq, err
	}
	ready := func() error {
		if s.v1 == nil || s.v1.member == "" {
			return skipped("没有建好 v1 的测试工作区")
		}
		if !s.v1.caps["review"] {
			return skipped("服务端未声明能力 review")
		}
		if made {
			return nil
		}
		r, err := s.c.do(http.MethodPost, v1Path(s.v1.ws, "/layers"), s.v1.leader, map[string]any{"id": layer, "name": "审核检查", "geometry_type": "Point", "crs": "EPSG:4490",
			"fields": []any{map[string]any{"id": "f1", "name": "点名", "type": "string"}}}, nil)
		if err != nil {
			return err
		}
		if r.status != http.StatusOK && r.status != http.StatusCreated {
			return fmt.Errorf("建图层：HTTP %d %s", r.status, clip(r.body))
		}
		made = true
		return nil
	}
	type review struct {
		Layer   string `json:"layer"`
		Row     string `json:"row"`
		Owner   string `json:"owner"`
		Seq     int64  `json:"seq"`
		State   string `json:"state"`
		Verdict *struct {
			State string `json:"state"`
			Note  string `json:"note"`
			By    string `json:"by"`
		} `json:"verdict"`
	}
	type marked struct {
		Reviews []review `json:"reviews"`
		Refused []struct {
			Row   string `json:"row"`
			Error string `json:"error"`
		} `json:"refused"`
	}
	type page struct {
		Layers  []string `json:"layers"`
		Reviews []review `json:"reviews"`
		Seq     int64    `json:"seq"`
		More    bool     `json:"more"`
	}
	mark := func(state, note string, base int64) (marked, error) {
		var out marked
		body := map[string]any{"state": state, "base_seq": base, "rows": []any{map[string]any{"layer": layer, "row": row}}}
		if note != "" {
			body["note"] = note
		}
		return out, do(http.MethodPost, "/reviews", s.v1.leader, body, http.StatusOK, "", &out)
	}
	// mine is what the member reads of the row's review.
	mine := func() (page, *review, error) {
		var p page
		if err := do(http.MethodGet, "/reviews?limit=1000", s.v1.member, nil, http.StatusOK, "", &p); err != nil {
			return p, nil, err
		}
		for i := range p.Reviews {
			if p.Reviews[i].Row == row {
				return p, &p.Reviews[i], nil
			}
		}
		return p, nil, nil
	}
	return []check{
		{section: "v1 §15.2", name: "只有组长能开图层的审核；没开的图层审不了", v1: true, run: func() error {
			if err := ready(); err != nil {
				return err
			}
			seq, err := push(0, "D001")
			if err != nil {
				return err
			}
			if got, err := mark("passed", "", seq); err != nil {
				return err
			} else if len(got.Refused) != 1 || got.Refused[0].Error != "not_reviewed" {
				return fmt.Errorf("没开审核的图层应该不收（not_reviewed）：%+v", got)
			}
			if err := do(http.MethodPut, "/reviews/layers/"+layer, s.v1.member, map[string]any{"on": true}, http.StatusForbidden, "forbidden", nil); err != nil {
				return fmt.Errorf("组员开审核：%w", err)
			}
			if err := do(http.MethodPut, "/reviews/layers/"+randomID(), s.v1.leader, map[string]any{"on": true}, http.StatusNotFound, "not_found", nil); err != nil {
				return fmt.Errorf("没有这个图层：%w", err)
			}
			if err := do(http.MethodPut, "/reviews/layers/"+layer, s.v1.leader, map[string]any{"on": true}, http.StatusOK, "", nil); err != nil {
				return err
			}
			p, r, err := mine()
			if err != nil {
				return err
			}
			on := false
			for _, l := range p.Layers {
				on = on || l == layer
			}
			if !on || r != nil {
				return fmt.Errorf("组员应该看到这个图层要审核，还没审过的行没有记录：%+v", p)
			}
			return nil
		}},
		{section: "v1 §15.3", name: "退回要写原因；没有 review 的不能审；拉取以后又变过的不收", v1: true, run: func() error {
			if err := ready(); err != nil {
				return err
			}
			var now struct {
				Seq int64 `json:"seq"`
			}
			if err := do(http.MethodGet, "/changes?since=0&limit=1000", s.v1.leader, nil, http.StatusOK, "", &now); err != nil {
				return err
			}
			rows := []any{map[string]any{"layer": layer, "row": row}}
			if err := do(http.MethodPost, "/reviews", s.v1.leader, map[string]any{"state": "returned", "base_seq": now.Seq, "rows": rows}, http.StatusBadRequest, "invalid", nil); err != nil {
				return fmt.Errorf("退回不写原因：%w", err)
			}
			if err := do(http.MethodPost, "/reviews", s.v1.member, map[string]any{"state": "passed", "base_seq": now.Seq, "rows": rows}, http.StatusForbidden, "forbidden", nil); err != nil {
				return fmt.Errorf("组员审：%w", err)
			}
			if got, err := mark("passed", "", 0); err != nil {
				return err
			} else if len(got.Refused) != 1 || got.Refused[0].Error != "changed" {
				return fmt.Errorf("审的不是现在的样子，应该不收（changed）：%+v", got)
			}
			got, err := mark("returned", "缺产状", now.Seq)
			if err != nil {
				return err
			}
			if len(got.Reviews) != 1 || got.Reviews[0].State != "returned" || got.Reviews[0].Verdict == nil || got.Reviews[0].Verdict.Note != "缺产状" || got.Reviews[0].Verdict.By != s.v1.leaderID {
				return fmt.Errorf("应该退回，带着原因和是谁退的：%+v", got)
			}
			return nil
		}},
		{section: "v1 §15.1", name: "采的人看得到退回的原因；改过以后变回待审，上次的原因还在", v1: true, run: func() error {
			if err := ready(); err != nil {
				return err
			}
			_, before, err := mine()
			if err != nil {
				return err
			}
			if before == nil || before.State != "returned" || before.Verdict == nil {
				return fmt.Errorf("组员应该看到退回的记录：%+v", before)
			}
			if before.Owner != s.v1.memberID {
				return fmt.Errorf("记录里应该写着是谁采的（%s）：%+v", s.v1.memberID, before)
			}
			seq, err := push(0, "D001a")
			if err != nil {
				return err
			}
			_, after, err := mine()
			if err != nil {
				return err
			}
			if after == nil || after.State != "pending" || after.Verdict == nil || after.Verdict.Note != "缺产状" || after.Seq <= before.Seq {
				return fmt.Errorf("改过以后应该是待审，留着上次的原因，seq 变大：%+v", after)
			}
			if _, err := mark("passed", "", seq); err != nil {
				return err
			}
			if _, r, err := mine(); err != nil || r == nil || r.State != "passed" {
				return fmt.Errorf("应该通过了：%+v %v", r, err)
			}
			return nil
		}},
	}
}
