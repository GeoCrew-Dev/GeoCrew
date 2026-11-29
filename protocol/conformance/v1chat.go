package main

import (
	"fmt"
	"net/http"
)

// v1ChatChecks cover chat (v1 section 11) in the workspace v1Checks made.
func (s *suite) v1ChatChecks() []check {
	ready := func() error {
		if s.v1 == nil || s.v1.member == "" {
			return skipped("没有建好 v1 的测试工作区")
		}
		return nil
	}
	return []check{
		{section: "v1 §11.1", name: "人人有大厅；建频道要 manage_channels，重名 409 name_taken", v1: true, run: func() error {
			if err := ready(); err != nil {
				return err
			}
			r, err := s.c.do(http.MethodGet, v1Path(s.v1.ws, "/channels"), s.v1.member, nil, nil)
			if err != nil {
				return err
			}
			if err := expect(r, http.StatusOK, ""); err != nil {
				return err
			}
			var chs []struct {
				ID      string `json:"id"`
				CanSend bool   `json:"can_send"`
			}
			if err := r.json(&chs); err != nil {
				return err
			}
			if len(chs) == 0 || chs[0].ID != "lobby" || !chs[0].CanSend {
				return fmt.Errorf("第一个应是能说话的大厅：%s", clip(r.body))
			}
			name := "检查" + randomID()[:6]
			r, err = s.c.do(http.MethodPost, v1Path(s.v1.ws, "/channels"), s.v1.member, map[string]any{"id": randomID(), "name": name}, nil)
			if err != nil {
				return err
			}
			if err := expect(r, http.StatusForbidden, "forbidden"); err != nil {
				return fmt.Errorf("组员建频道：%w", err)
			}
			id := randomID()
			r, err = s.c.do(http.MethodPost, v1Path(s.v1.ws, "/channels"), s.v1.leader, map[string]any{"id": id, "name": name}, nil)
			if err != nil {
				return err
			}
			if err := expect(r, http.StatusCreated, ""); err != nil {
				return fmt.Errorf("组长建频道：%w", err)
			}
			r, err = s.c.do(http.MethodPost, v1Path(s.v1.ws, "/channels"), s.v1.leader, map[string]any{"id": randomID(), "name": name}, nil)
			if err != nil {
				return err
			}
			if err := expect(r, http.StatusConflict, "name_taken"); err != nil {
				return err
			}
			r, err = s.c.do(http.MethodDelete, v1Path(s.v1.ws, "/channels/"+id), s.v1.leader, nil, nil)
			if err != nil {
				return err
			}
			return expect(r, http.StatusNoContent, "")
		}},
		{section: "v1 §11.3", name: "同一个 id 重发只算一条；文件没传完 409 not_uploaded", v1: true, run: func() error {
			if err := ready(); err != nil {
				return err
			}
			body := map[string]any{"id": randomID(), "text": "一致性检查"}
			r, err := s.c.do(http.MethodPost, v1Path(s.v1.ws, "/channels/lobby/messages"), s.v1.member, body, nil)
			if err != nil {
				return err
			}
			if err := expect(r, http.StatusCreated, ""); err != nil {
				return err
			}
			r, err = s.c.do(http.MethodPost, v1Path(s.v1.ws, "/channels/lobby/messages"), s.v1.member, body, nil)
			if err != nil {
				return err
			}
			if err := expect(r, http.StatusOK, ""); err != nil {
				return fmt.Errorf("重发：%w", err)
			}
			voice := map[string]any{"sha256": sha256Hex([]byte(randomID())), "type": "audio/mp4", "size": 3, "name": "语音.m4a", "duration_ms": 2000}
			r, err = s.c.do(http.MethodPost, v1Path(s.v1.ws, "/channels/lobby/messages"), s.v1.member, map[string]any{"id": randomID(), "files": []any{voice}}, nil)
			if err != nil {
				return err
			}
			return expect(r, http.StatusConflict, "not_uploaded")
		}},
		{section: "v1 §11.2", name: "私信只有两个人看得到", v1: true, run: func() error {
			if err := ready(); err != nil {
				return err
			}
			r, err := s.c.do(http.MethodPost, v1Path(s.v1.ws, "/dms"), s.v1.member, map[string]any{"member": s.v1.memberID}, nil)
			if err != nil {
				return err
			}
			if err := expect(r, http.StatusBadRequest, "invalid"); err != nil {
				return fmt.Errorf("和自己私信：%w", err)
			}
			r, err = s.c.do(http.MethodPost, v1Path(s.v1.ws, "/dms"), s.v1.member, map[string]any{"member": s.v1.leaderID}, nil)
			if err != nil {
				return err
			}
			if err := expect(r, http.StatusOK, ""); err != nil {
				return err
			}
			var dm struct {
				ID     string `json:"id"`
				Kind   string `json:"kind"`
				Member string `json:"member"`
			}
			if err := r.json(&dm); err != nil {
				return err
			}
			if dm.Kind != "dm" || dm.Member != s.v1.leaderID {
				return fmt.Errorf("私信应是 kind dm、对方是组长：%s", clip(r.body))
			}
			return nil
		}},
	}
}
