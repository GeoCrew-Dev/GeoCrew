package main

import (
	"fmt"
	"net/http"
	"strings"
)

// v1WebChecks cover the web console's sign-in (v1 section 12) in the workspace v1Checks made.
func (s *suite) v1WebChecks() []check {
	return []check{
		{section: "v1 §12.1 §12.2 §12.3", name: "手机确认登录码后网页拿到 HttpOnly 的会话 Cookie；改动要带 X-GeoCrew-Web；回应不进缓存", v1: true, run: func() error {
			if s.v1 == nil || s.v1.member == "" {
				return skipped("没有建好 v1 的测试工作区")
			}
			r, err := s.c.do(http.MethodPost, "/api/v1/web/logins", "", map[string]any{"device": "一致性检查"}, nil)
			if err != nil {
				return err
			}
			if err := expect(r, http.StatusCreated, ""); err != nil {
				return err
			}
			if r.header.Get("Cache-Control") != "no-store" {
				return fmt.Errorf("v1 的回应应带 Cache-Control: no-store，实际是 %q", r.header.Get("Cache-Control"))
			}
			var login struct{ ID, Code string }
			if err := r.json(&login); err != nil {
				return err
			}
			claim := "/api/v1/web/logins/" + login.ID + "/claim"
			r, err = s.c.do(http.MethodPost, claim, "", nil, nil)
			if err != nil {
				return err
			}
			if err := expect(r, http.StatusAccepted, ""); err != nil {
				return fmt.Errorf("手机确认前：%w", err)
			}
			r, err = s.c.do(http.MethodGet, v1Path(s.v1.ws, "/web-logins/"+login.Code), s.v1.member, nil, nil)
			if err != nil {
				return err
			}
			var preview struct{ Device string }
			if err := expect(r, http.StatusOK, ""); err != nil {
				return fmt.Errorf("手机先看设备名：%w", err)
			}
			if err := r.json(&preview); err != nil {
				return err
			}
			if preview.Device != "一致性检查" {
				return fmt.Errorf("设备名应是网页报的：%s", clip(r.body))
			}
			r, err = s.c.do(http.MethodPost, v1Path(s.v1.ws, "/web-logins"), s.v1.member, map[string]any{"code": login.Code}, nil)
			if err != nil {
				return err
			}
			if err := expect(r, http.StatusOK, ""); err != nil {
				return fmt.Errorf("手机确认：%w", err)
			}
			r, err = s.c.do(http.MethodPost, claim, "", nil, nil)
			if err != nil {
				return err
			}
			if err := expect(r, http.StatusOK, ""); err != nil {
				return fmt.Errorf("取结果：%w", err)
			}
			var cookie string
			for _, c := range (&http.Response{Header: r.header}).Cookies() {
				if c.Name == "geocrew_session" {
					if !c.HttpOnly || c.SameSite != http.SameSiteStrictMode {
						return fmt.Errorf("会话 Cookie 应是 HttpOnly、SameSite=Strict：%s", r.header.Get("Set-Cookie"))
					}
					cookie = c.Name + "=" + c.Value
				}
			}
			if cookie == "" {
				return fmt.Errorf("没有设会话 Cookie：%s", strings.Join(r.header.Values("Set-Cookie"), "; "))
			}
			r, err = s.c.do(http.MethodGet, "/api/v1/web/session", "", nil, map[string]string{"Cookie": cookie})
			if err != nil {
				return err
			}
			if err := expect(r, http.StatusOK, ""); err != nil {
				return fmt.Errorf("用 Cookie 读会话：%w", err)
			}
			r, err = s.c.do(http.MethodPost, "/api/v1/web/logout", "", nil, map[string]string{"Cookie": cookie})
			if err != nil {
				return err
			}
			if err := expect(r, http.StatusForbidden, "forbidden"); err != nil {
				return fmt.Errorf("不带 X-GeoCrew-Web 的改动：%w", err)
			}
			r, err = s.c.do(http.MethodPost, "/api/v1/web/logout", "", nil, map[string]string{"Cookie": cookie, "X-GeoCrew-Web": "1"})
			if err != nil {
				return err
			}
			return expect(r, http.StatusNoContent, "")
		}},
	}
}
