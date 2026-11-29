package main

import (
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
	}
}
