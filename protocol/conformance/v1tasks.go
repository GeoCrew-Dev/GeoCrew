package main

import (
	"fmt"
	"net/http"
	"time"
)

// v1TaskChecks cover tasks (v1 section 14) in the workspace v1Checks made.
func (s *suite) v1TaskChecks() []check {
	ready := func() error {
		if s.v1 == nil || s.v1.member == "" {
			return skipped("没有建好 v1 的测试工作区")
		}
		if !s.v1.caps["tasks"] {
			return skipped("服务端未声明能力 tasks")
		}
		return nil
	}
	type task struct {
		ID        string `json:"id"`
		Seq       int64  `json:"seq"`
		Version   int64  `json:"version"`
		CanEdit   bool   `json:"can_edit"`
		Assignees []struct {
			Member string `json:"member"`
			State  string `json:"state"`
		} `json:"assignees"`
	}
	spot := map[string]any{"type": "Point", "coordinates": []float64{116.391, 39.907}}
	give := func(token, by string, assignees ...string) (task, error) {
		var t task
		r, err := s.c.do(http.MethodPost, v1Path(s.v1.ws, "/tasks"), token, map[string]any{"id": by, "text": "一致性检查", "geometry": spot, "assignees": assignees}, nil)
		if err != nil {
			return t, err
		}
		if err := expect(r, http.StatusCreated, ""); err != nil {
			return t, err
		}
		return t, r.json(&t)
	}
	// list is what token's member reads after seq: the tasks and the ones gone.
	list := func(token string, after int64) (map[string]task, map[string]bool, int64, error) {
		r, err := s.c.do(http.MethodGet, v1Path(s.v1.ws, fmt.Sprintf("/tasks?after=%d&limit=500", after)), token, nil, nil)
		if err != nil {
			return nil, nil, 0, err
		}
		if err := expect(r, http.StatusOK, ""); err != nil {
			return nil, nil, 0, err
		}
		var page struct {
			Tasks []task   `json:"tasks"`
			Gone  []string `json:"gone"`
			Seq   int64    `json:"seq"`
		}
		if err := r.json(&page); err != nil {
			return nil, nil, 0, err
		}
		tasks, gone := map[string]task{}, map[string]bool{}
		for _, t := range page.Tasks {
			tasks[t.ID] = t
		}
		for _, id := range page.Gone {
			gone[id] = true
		}
		return tasks, gone, page.Seq, nil
	}
	return []check{
		{section: "v1 §14.2", name: "派任务：同一个 id 重发只算一个，派给不是成员的 400", v1: true, run: func() error {
			if err := ready(); err != nil {
				return err
			}
			id := randomID()
			t, err := give(s.v1.leader, id, s.v1.memberID)
			if err != nil {
				return err
			}
			if t.ID != id || t.Version != 1 || !t.CanEdit || len(t.Assignees) != 1 || t.Assignees[0].State != "sent" {
				return fmt.Errorf("新任务应是第 1 版、派的人能改、被派的人还没看到：%+v", t)
			}
			r, err := s.c.do(http.MethodPost, v1Path(s.v1.ws, "/tasks"), s.v1.leader, map[string]any{"id": id, "text": "一致性检查", "geometry": spot, "assignees": []string{s.v1.memberID}}, nil)
			if err != nil {
				return err
			}
			if err := expect(r, http.StatusOK, ""); err != nil {
				return fmt.Errorf("重发：%w", err)
			}
			r, err = s.c.do(http.MethodPost, v1Path(s.v1.ws, "/tasks"), s.v1.leader, map[string]any{"id": randomID(), "text": "x", "geometry": spot, "assignees": []string{"nobody"}}, nil)
			if err != nil {
				return err
			}
			if err := expect(r, http.StatusBadRequest, "invalid"); err != nil {
				return fmt.Errorf("派给不是成员的：%w", err)
			}
			r, err = s.c.do(http.MethodPost, v1Path(s.v1.ws, "/tasks"), s.v1.leader, map[string]any{"id": randomID(), "text": "x", "geometry": spot,
				"ref": map[string]any{"kind": "feature", "layer": randomID(), "row": randomID()}, "assignees": []string{s.v1.memberID}}, nil)
			if err != nil {
				return err
			}
			return expect(r, http.StatusConflict, "unknown_row")
		}},
		{section: "v1 §14.3", name: "被派的人回报；早于已记下的回报不采用；组长派的组员改不了", v1: true, run: func() error {
			if err := ready(); err != nil {
				return err
			}
			id := randomID()
			if _, err := give(s.v1.leader, id, s.v1.memberID); err != nil {
				return err
			}
			report := func(token string, body map[string]any) (response, error) {
				return s.c.do(http.MethodPut, v1Path(s.v1.ws, "/tasks/"+id+"/report"), token, body, nil)
			}
			now := time.Now().UTC()
			r, err := report(s.v1.member, map[string]any{"state": "done", "note": "做完了", "at": now, "client_now": now})
			if err != nil {
				return err
			}
			if err := expect(r, http.StatusOK, ""); err != nil {
				return err
			}
			r, err = report(s.v1.member, map[string]any{"state": "doing", "at": now.Add(-time.Hour), "client_now": now})
			if err != nil {
				return err
			}
			var t task
			if err := expect(r, http.StatusOK, ""); err != nil {
				return err
			}
			if err := r.json(&t); err != nil {
				return err
			}
			if len(t.Assignees) != 1 || t.Assignees[0].State != "done" || t.CanEdit {
				return fmt.Errorf("一小时前的回报不该盖掉刚才的，组员也不能改组长派的：%s", clip(r.body))
			}
			r, err = report(s.v1.leader, map[string]any{"state": "done"})
			if err != nil {
				return err
			}
			if err := expect(r, http.StatusNotFound, "not_found"); err != nil {
				return fmt.Errorf("没派给他的人回报：%w", err)
			}
			r, err = s.c.do(http.MethodPatch, v1Path(s.v1.ws, "/tasks/"+id), s.v1.member, map[string]any{"cancelled": true, "base_version": 1}, nil)
			if err != nil {
				return err
			}
			if err := expect(r, http.StatusForbidden, "forbidden"); err != nil {
				return fmt.Errorf("组员取消组长派的：%w", err)
			}
			r, err = s.c.do(http.MethodPatch, v1Path(s.v1.ws, "/tasks/"+id), s.v1.leader, map[string]any{"text": "改了", "base_version": 9}, nil)
			if err != nil {
				return err
			}
			return expect(r, http.StatusConflict, "stale")
		}},
		{section: "v1 §14.4", name: "没派给我的看不到；不再派给我的在 gone 里", v1: true, run: func() error {
			if err := ready(); err != nil {
				return err
			}
			mine, others := randomID(), randomID()
			if _, err := give(s.v1.leader, mine, s.v1.memberID); err != nil {
				return err
			}
			if _, err := give(s.v1.leader, others, s.v1.leaderID); err != nil {
				return err
			}
			tasks, _, seq, err := list(s.v1.member, 0)
			if err != nil {
				return err
			}
			if _, ok := tasks[mine]; !ok {
				return fmt.Errorf("派给我的不在列表里")
			}
			if _, ok := tasks[others]; ok {
				return fmt.Errorf("没派给我的也在列表里")
			}
			r, err := s.c.do(http.MethodGet, v1Path(s.v1.ws, "/tasks/"+others), s.v1.member, nil, nil)
			if err != nil {
				return err
			}
			if err := expect(r, http.StatusNotFound, "not_found"); err != nil {
				return err
			}
			r, err = s.c.do(http.MethodPatch, v1Path(s.v1.ws, "/tasks/"+mine), s.v1.leader, map[string]any{"assignees": []string{s.v1.leaderID}, "base_version": 1}, nil)
			if err != nil {
				return err
			}
			if err := expect(r, http.StatusOK, ""); err != nil {
				return err
			}
			tasks, gone, _, err := list(s.v1.member, seq)
			if err != nil {
				return err
			}
			if _, ok := tasks[mine]; ok || !gone[mine] {
				return fmt.Errorf("不再派给我的应该在 gone 里")
			}
			return nil
		}},
	}
}
