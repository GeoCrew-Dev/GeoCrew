package main

import (
	"encoding/json"
	"fmt"
	"net/http"
	"strings"
)

// v1AIChecks cover the team's AI model service (v1 section 13) in the workspace v1Checks made.
func (s *suite) v1AIChecks() []check {
	ready := func() error {
		if s.v1 == nil || s.v1.member == "" {
			return skipped("没有建好 v1 的测试工作区")
		}
		return nil
	}
	return []check{
		{section: "v1 §13.1 §13.4", name: "只有组长能设团队的模型服务；地址要 https；Key 谁也读不到", v1: true, run: func() error {
			if err := ready(); err != nil {
				return err
			}
			settings := map[string]any{"enabled": true, "base_url": "https://ai.invalid/v1", "model": "conformance", "key": "sk-conformance-secret"}
			r, err := s.c.do(http.MethodPut, v1Path(s.v1.ws, "/ai"), s.v1.member, settings, nil)
			if err != nil {
				return err
			}
			if err := expect(r, http.StatusForbidden, "forbidden"); err != nil {
				return fmt.Errorf("组员设置：%w", err)
			}
			plain := map[string]any{"enabled": true, "base_url": "http://ai.invalid/v1", "model": "conformance", "key": "k"}
			r, err = s.c.do(http.MethodPut, v1Path(s.v1.ws, "/ai"), s.v1.leader, plain, nil)
			if err != nil {
				return err
			}
			if err := expect(r, http.StatusBadRequest, "invalid"); err != nil {
				return fmt.Errorf("http 地址：%w", err)
			}
			r, err = s.c.do(http.MethodPut, v1Path(s.v1.ws, "/ai"), s.v1.leader, settings, nil)
			if err != nil {
				return err
			}
			if err := expect(r, http.StatusOK, ""); err != nil {
				return fmt.Errorf("组长设置：%w", err)
			}
			for _, who := range []string{s.v1.leader, s.v1.member} {
				r, err = s.c.do(http.MethodGet, v1Path(s.v1.ws, "/ai"), who, nil, nil)
				if err != nil {
					return err
				}
				if err := expect(r, http.StatusOK, ""); err != nil {
					return err
				}
				if strings.Contains(string(r.body), "sk-conformance-secret") {
					return fmt.Errorf("回应里有 Key：%s", clip(r.body))
				}
			}
			return nil
		}},
		{section: "v1 §13.2", name: "服务连不上时问模型返回 502 upstream", v1: true, run: func() error {
			if err := ready(); err != nil {
				return err
			}
			chat := map[string]any{"messages": []map[string]string{{"role": "user", "content": "hi"}}}
			r, err := s.c.do(http.MethodPost, v1Path(s.v1.ws, "/ai/chat/completions"), s.v1.member, chat, nil)
			if err != nil {
				return err
			}
			if err := expect(r, http.StatusBadGateway, "upstream"); err != nil {
				return err
			}
			// Off again: the workspace is shared with the other checks.
			r, err = s.c.do(http.MethodPut, v1Path(s.v1.ws, "/ai"), s.v1.leader, map[string]any{"enabled": false, "base_url": "https://ai.invalid/v1", "model": "conformance", "key": ""}, nil)
			if err != nil {
				return err
			}
			return expect(r, http.StatusOK, "")
		}},
		{section: "v1 §13.3", name: "只有组长能开、能读对话记录；开着时所有人都看得到；关掉就删光", v1: true, run: func() error {
			if err := ready(); err != nil {
				return err
			}
			path := v1Path(s.v1.ws, "/ai/logging")
			r, err := s.c.do(http.MethodPut, path, s.v1.member, map[string]any{"enabled": true}, nil)
			if err != nil {
				return err
			}
			if err := expect(r, http.StatusForbidden, "forbidden"); err != nil {
				return fmt.Errorf("组员开记录：%w", err)
			}
			r, err = s.c.do(http.MethodPut, path, s.v1.leader, map[string]any{"enabled": true, "days": 31}, nil)
			if err != nil {
				return err
			}
			if err := expect(r, http.StatusBadRequest, "invalid"); err != nil {
				return fmt.Errorf("保留 31 天：%w", err)
			}
			r, err = s.c.do(http.MethodPut, path, s.v1.leader, map[string]any{"enabled": true, "days": 2}, nil)
			if err != nil {
				return err
			}
			if err := expect(r, http.StatusOK, ""); err != nil {
				return fmt.Errorf("组长开记录：%w", err)
			}
			var view struct {
				Logging *struct {
					Enabled bool    `json:"enabled"`
					Days    int     `json:"days"`
					Since   *string `json:"since"`
				} `json:"logging"`
			}
			if r, err = s.c.do(http.MethodGet, v1Path(s.v1.ws, "/ai"), s.v1.member, nil, nil); err != nil {
				return err
			}
			if err := json.Unmarshal(r.body, &view); err != nil {
				return fmt.Errorf("GET /ai：%w", err)
			}
			if view.Logging == nil || !view.Logging.Enabled || view.Logging.Days != 2 || view.Logging.Since == nil {
				return fmt.Errorf("组员看到的 logging 不对：%+v", view.Logging)
			}
			r, err = s.c.do(http.MethodGet, v1Path(s.v1.ws, "/ai/logs"), s.v1.member, nil, nil)
			if err != nil {
				return err
			}
			if err := expect(r, http.StatusForbidden, "forbidden"); err != nil {
				return fmt.Errorf("组员读记录：%w", err)
			}
			r, err = s.c.do(http.MethodGet, v1Path(s.v1.ws, "/ai/logs?limit=201"), s.v1.leader, nil, nil)
			if err != nil {
				return err
			}
			if err := expect(r, http.StatusBadRequest, "invalid"); err != nil {
				return fmt.Errorf("一页 201 条：%w", err)
			}
			if r, err = s.c.do(http.MethodPut, path, s.v1.leader, map[string]any{"enabled": false}, nil); err != nil {
				return err
			}
			if err := expect(r, http.StatusOK, ""); err != nil {
				return fmt.Errorf("组长关记录：%w", err)
			}
			view.Logging = nil
			if err := json.Unmarshal(r.body, &view); err != nil {
				return err
			}
			if view.Logging == nil || view.Logging.Enabled || view.Logging.Since != nil {
				return fmt.Errorf("关掉后 logging 不对：%+v", view.Logging)
			}
			var logs []any
			if r, err = s.c.do(http.MethodGet, v1Path(s.v1.ws, "/ai/logs"), s.v1.leader, nil, nil); err != nil {
				return err
			}
			if err := expect(r, http.StatusOK, ""); err != nil {
				return err
			}
			if err := json.Unmarshal(r.body, &logs); err != nil {
				return err
			}
			if len(logs) != 0 {
				return fmt.Errorf("关掉后还有 %d 条记录", len(logs))
			}
			return nil
		}},
	}
}
