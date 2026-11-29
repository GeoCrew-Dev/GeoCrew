package main

import (
	"errors"
	"fmt"
	"net/http"
	"strings"
	"time"
)

// v1State is what the protocol v1 checks learn: a workspace of their own,
// made through v1, with a leader and a member.
type v1State struct {
	caps               map[string]bool
	ws, invite         string
	leader, member     string // tokens
	leaderID, memberID string
}

type v1Joined struct {
	Workspace struct {
		ID         string `json:"id"`
		Leader     string `json:"leader"`
		InviteCode string `json:"invite_code"`
	} `json:"workspace"`
	Member struct {
		ID    string   `json:"id"`
		Roles []string `json:"roles"`
	} `json:"member"`
	Token string `json:"token"`
}

func v1Path(ws, rest string) string { return "/api/v1/workspaces/" + ws + rest }

// v1Checks cover protocol v1 as far as servers serve it (protocol-v1.md).
// A server without /api/v1/info skips them.
func (s *suite) v1Checks() []check {
	ready := func() error {
		if s.v1.member == "" {
			return skipped("没有建好 v1 的测试工作区")
		}
		return nil
	}
	return []check{
		{section: "v1 §3.3", name: "/api/v1/info 声明协议 1、能力和上限", run: func() error {
			r, err := s.c.do(http.MethodGet, "/api/v1/info", "", nil, nil)
			if err != nil {
				return err
			}
			if r.status == http.StatusNotFound {
				return skipped("服务端还没有协议 v1")
			}
			if err := expect(r, http.StatusOK, ""); err != nil {
				return err
			}
			var info struct {
				Protocol     int      `json:"protocol"`
				Capabilities []string `json:"capabilities"`
				Limits       *struct {
					MaxPushBatch int   `json:"max_push_batch"`
					MaxPullBatch int   `json:"max_pull_batch"`
					MaxFileSize  int64 `json:"max_file_size"`
				} `json:"limits"`
			}
			if err := r.json(&info); err != nil {
				return err
			}
			if info.Protocol != 1 {
				return fmt.Errorf("protocol 为 %d，应为 1", info.Protocol)
			}
			if info.Capabilities == nil || info.Limits == nil || info.Limits.MaxPushBatch < 1 || info.Limits.MaxPullBatch < 1 || info.Limits.MaxFileSize < 1 {
				return fmt.Errorf("缺 capabilities 或 limits：%s", clip(r.body))
			}
			s.v1 = &v1State{caps: map[string]bool{}}
			for _, c := range info.Capabilities {
				s.v1.caps[c] = true
			}
			return nil
		}},
		{section: "v1 §3.4", name: "建工作区：创建人是组长，看得到邀请码", v1: true, run: func() error {
			if !s.v1.caps["create"] {
				return skipped("服务端未声明能力 create")
			}
			r, err := s.c.do(http.MethodPost, "/api/v1/workspaces", "", map[string]any{"name": "一致性检查 v1", "nickname": "组长", "device": "conformance"}, nil)
			if err != nil {
				return err
			}
			if err := expect(r, http.StatusCreated, ""); err != nil {
				return err
			}
			var j v1Joined
			if err := r.json(&j); err != nil {
				return err
			}
			if j.Token == "" || j.Workspace.ID == "" || j.Workspace.Leader != j.Member.ID || j.Member.Roles == nil {
				return fmt.Errorf("返回的 {workspace, member, token} 不全，或组长不是创建人：%s", clip(r.body))
			}
			code := j.Workspace.InviteCode
			if len(code) != 8 || strings.ContainsAny(strings.ToUpper(code), lookAlikes) {
				return fmt.Errorf("邀请码 %q 应为 8 位，不含 0、O、1、I", code)
			}
			s.v1.ws, s.v1.invite, s.v1.leader, s.v1.leaderID = j.Workspace.ID, code, j.Token, j.Member.ID
			return nil
		}},
		{section: "v1 §3.4", name: "加入：邀请码不分大小写，新成员只有组员身份、看不到邀请码", v1: true, run: func() error {
			if s.v1.ws == "" {
				return skipped("没有建好 v1 的测试工作区")
			}
			r, err := s.c.do(http.MethodPost, "/api/v1/join", "", map[string]any{"invite_code": "WRQNG234", "nickname": "x", "device": "conformance"}, nil)
			if err != nil {
				return err
			}
			if err := expect(r, http.StatusNotFound, "bad_invite"); err != nil {
				return fmt.Errorf("错误的邀请码：%w", err)
			}
			r, err = s.c.do(http.MethodPost, "/api/v1/join", "", map[string]any{"invite_code": strings.ToLower(s.v1.invite), "nickname": "组员", "device": "conformance"}, nil)
			if err != nil {
				return err
			}
			if err := expect(r, http.StatusOK, ""); err != nil {
				return err
			}
			var j v1Joined
			if err := r.json(&j); err != nil {
				return err
			}
			if j.Token == "" || j.Member.ID == s.v1.leaderID || len(j.Member.Roles) != 0 || j.Workspace.InviteCode != "" {
				return fmt.Errorf("新成员应有自己的令牌、只有组员身份、看不到邀请码：%s", clip(r.body))
			}
			s.v1.member, s.v1.memberID = j.Token, j.Member.ID
			return nil
		}},
		{section: "v1 §3.4", name: "令牌：没有、错误或 v0 的令牌都是 401 unauthorized", v1: true, run: func() error {
			if err := ready(); err != nil {
				return err
			}
			tokens := []struct{ what, token string }{{"没有令牌", ""}, {"错误的令牌", "not-a-token"}}
			if s.leader != "" {
				tokens = append(tokens, struct{ what, token string }{"v0 的令牌", s.leader})
			}
			for _, t := range tokens {
				r, err := s.c.do(http.MethodGet, v1Path(s.v1.ws, ""), t.token, nil, nil)
				if err != nil {
					return err
				}
				if err := expect(r, http.StatusUnauthorized, "unauthorized"); err != nil {
					return fmt.Errorf("%s：%w", t.what, err)
				}
			}
			r, err := s.c.do(http.MethodGet, v1Path(s.v1.ws, ""), s.v1.member, nil, nil)
			if err != nil {
				return err
			}
			if err := expect(r, http.StatusOK, ""); err != nil {
				return fmt.Errorf("组员读工作区：%w", err)
			}
			var ws struct {
				ID            string `json:"id"`
				AccessVersion *int64 `json:"access_version"`
			}
			if err := r.json(&ws); err != nil {
				return err
			}
			if ws.ID != s.v1.ws || ws.AccessVersion == nil {
				return fmt.Errorf("工作区信息应带 id 和 access_version：%s", clip(r.body))
			}
			return nil
		}},
		{section: "v1 §5.1", name: "改名和归档要 manage_workspace，重置邀请码要 manage_members，旧码作废", v1: true, run: func() error {
			if err := ready(); err != nil {
				return err
			}
			for _, f := range []struct{ what, method, path, permission string }{
				{"组员改名", http.MethodPatch, "", "manage_workspace"},
				{"组员重置邀请码", http.MethodPost, "/invite/reset", "manage_members"},
			} {
				r, err := s.c.do(f.method, v1Path(s.v1.ws, f.path), s.v1.member, map[string]any{"name": "组员改名"}, nil)
				if err != nil {
					return err
				}
				if err := expect(r, http.StatusForbidden, "forbidden"); err != nil {
					return fmt.Errorf("%s：%w", f.what, err)
				}
				var body struct {
					Permission string `json:"permission"`
				}
				if err := r.json(&body); err != nil {
					return err
				}
				if body.Permission != f.permission {
					return fmt.Errorf("%s：permission 为 %q，应写明缺 %s（v1 §3.2）", f.what, body.Permission, f.permission)
				}
			}
			r, err := s.c.do(http.MethodPatch, v1Path(s.v1.ws, ""), s.v1.leader, map[string]any{"name": "一致性检查 v1 改名", "archived": true}, nil)
			if err != nil {
				return err
			}
			if err := expect(r, http.StatusOK, ""); err != nil {
				return fmt.Errorf("组长改名并归档：%w", err)
			}
			// Reopen whatever happens below, so a failure leaves the workspace usable.
			defer s.c.do(http.MethodPatch, v1Path(s.v1.ws, ""), s.v1.leader, map[string]any{"archived": false}, nil)
			var ws struct {
				Name       string `json:"name"`
				ArchivedAt string `json:"archived_at"`
			}
			if err := r.json(&ws); err != nil {
				return err
			}
			if _, err := time.Parse(time.RFC3339, ws.ArchivedAt); err != nil || ws.Name != "一致性检查 v1 改名" {
				return fmt.Errorf("改名并归档后应返回新名称和 archived_at：%s", clip(r.body))
			}
			if r, err := s.c.do(http.MethodPost, "/api/v1/join", "", map[string]any{"invite_code": s.v1.invite, "nickname": "归档后", "device": "conformance"}, nil); err != nil {
				return err
			} else if err := expect(r, http.StatusConflict, "archived"); err != nil {
				return fmt.Errorf("归档后加入：%w", err)
			}
			if r, err := s.c.do(http.MethodPatch, v1Path(s.v1.ws, ""), s.v1.leader, map[string]any{"archived": false}, nil); err != nil {
				return err
			} else if err := expect(r, http.StatusOK, ""); err != nil {
				return fmt.Errorf("重新打开：%w", err)
			}
			r, err = s.c.do(http.MethodPost, v1Path(s.v1.ws, "/invite/reset"), s.v1.leader, nil, nil)
			if err != nil {
				return err
			}
			if err := expect(r, http.StatusOK, ""); err != nil {
				return fmt.Errorf("组长重置邀请码：%w", err)
			}
			var reset struct {
				InviteCode string `json:"invite_code"`
			}
			if err := r.json(&reset); err != nil {
				return err
			}
			if reset.InviteCode == "" || reset.InviteCode == s.v1.invite {
				return errors.New("重置后应返回新的邀请码")
			}
			r, err = s.c.do(http.MethodPost, "/api/v1/join", "", map[string]any{"invite_code": s.v1.invite, "nickname": "旧码", "device": "conformance"}, nil)
			if err != nil {
				return err
			}
			if err := expect(r, http.StatusNotFound, "bad_invite"); err != nil {
				return fmt.Errorf("用旧邀请码加入：%w", err)
			}
			s.v1.invite = reset.InviteCode
			return nil
		}},
		{section: "v1 §10.1 §10.2", name: "实时通道：带令牌升级成 WebSocket，第一条是 hello（自己、序号、权限版本、在线的人）；令牌不对不升级", v1: true, run: func() error {
			if err := ready(); err != nil {
				return err
			}
			status, hello, err := s.c.wsFirst(v1Path(s.v1.ws, "/ws"), s.v1.member)
			if err != nil {
				return err
			}
			if status != http.StatusSwitchingProtocols {
				return fmt.Errorf("升级实时通道返回 %d", status)
			}
			online, _ := hello["online"].([]any)
			if hello["type"] != "hello" || hello["member"] == nil || hello["seq"] == nil || hello["access_version"] == nil || len(online) == 0 {
				return fmt.Errorf("第一条不是完整的 hello：%v", hello)
			}
			if status, _, err := s.c.wsFirst(v1Path(s.v1.ws, "/ws"), "wrong"); err != nil {
				return err
			} else if status != http.StatusUnauthorized {
				return fmt.Errorf("令牌不对时返回 %d，应为 401", status)
			}
			return nil
		}},
		{section: "v1 §5.8", name: "GET /access 给出自己算好的权限：组员和组长各自的", v1: true, run: func() error {
			if err := ready(); err != nil {
				return err
			}
			var got struct {
				Leader      *bool          `json:"leader"`
				Permissions map[string]any `json:"permissions"`
				Layers      map[string]any `json:"layers"`
			}
			for _, c := range []struct {
				token  string
				leader bool
			}{{s.v1.member, false}, {s.v1.leader, true}} {
				r, err := s.c.do(http.MethodGet, v1Path(s.v1.ws, "/access"), c.token, nil, nil)
				if err != nil {
					return err
				}
				if err := expect(r, http.StatusOK, ""); err != nil {
					return err
				}
				if err := r.json(&got); err != nil {
					return err
				}
				if got.Leader == nil || *got.Leader != c.leader || got.Permissions["keep_rows"] == nil || got.Permissions["view_rows"] == nil || got.Layers == nil {
					return fmt.Errorf("leader %v 的 /access 缺项：%+v", c.leader, got)
				}
				if c.leader && got.Permissions["manage_members"] != true {
					return fmt.Errorf("组长的 /access 应有全部权限：%+v", got.Permissions)
				}
			}
			return nil
		}},
		{section: "v1 §4.8 §5.1", name: "工作区类型填好组员身份，兜底天数由组长设，凭邀请码先看能看、能留、能导出什么", v1: true, run: func() error {
			type preview struct {
				Name       string `json:"name"`
				ViewRows   string `json:"view_rows"`
				KeepRows   string `json:"keep_rows"`
				ExportData *bool  `json:"export_data"`
			}
			look := func(code string) (preview, error) {
				var p preview
				r, err := s.c.do(http.MethodGet, "/api/v1/invites/"+strings.ToLower(code), "", nil, nil)
				if err != nil {
					return p, err
				}
				if err := expect(r, http.StatusOK, ""); err != nil {
					return p, fmt.Errorf("凭邀请码看工作区：%w", err)
				}
				return p, r.json(&p)
			}
			p, err := look(s.v1.invite)
			if err != nil {
				return err
			}
			if p.Name == "" || p.ViewRows != "all" || p.KeepRows != "all" || p.ExportData == nil || !*p.ExportData {
				return fmt.Errorf("默认的共享工作区凭邀请码看到的应是全看、全留、能导出：%+v", p)
			}
			if r, err := s.c.do(http.MethodGet, "/api/v1/invites/NOPE2345", "", nil, nil); err != nil {
				return err
			} else if err := expect(r, http.StatusNotFound, "bad_invite"); err != nil {
				return fmt.Errorf("不存在的邀请码：%w", err)
			}
			var ws struct {
				KeepLeaseDays *int `json:"keep_lease_days"`
			}
			r, err := s.c.do(http.MethodGet, v1Path(s.v1.ws, ""), s.v1.member, nil, nil)
			if err != nil {
				return err
			}
			if err := expect(r, http.StatusOK, ""); err != nil {
				return err
			}
			if err := r.json(&ws); err != nil {
				return err
			}
			if ws.KeepLeaseDays == nil || *ws.KeepLeaseDays != 3 {
				return fmt.Errorf("新工作区的 keep_lease_days 应为 3：%v", ws.KeepLeaseDays)
			}
			if r, err := s.c.do(http.MethodPatch, v1Path(s.v1.ws, ""), s.v1.member, map[string]any{"keep_lease_days": 7}, nil); err != nil {
				return err
			} else if err := expect(r, http.StatusForbidden, ""); err != nil {
				return fmt.Errorf("组员改兜底天数：%w", err)
			}
			if r, err := s.c.do(http.MethodPatch, v1Path(s.v1.ws, ""), s.v1.leader, map[string]any{"keep_lease_days": 366}, nil); err != nil {
				return err
			} else if err := expect(r, http.StatusBadRequest, "invalid"); err != nil {
				return fmt.Errorf("兜底天数超过 365：%w", err)
			}
			if r, err := s.c.do(http.MethodPatch, v1Path(s.v1.ws, ""), s.v1.leader, map[string]any{"keep_lease_days": 3}, nil); err != nil {
				return err
			} else if err := expect(r, http.StatusOK, ""); err != nil {
				return fmt.Errorf("组长改兜底天数：%w", err)
			}
			body := map[string]any{"name": "一致性检查 保密", "nickname": "组长", "device": "conformance", "type": "secret"}
			if r, err := s.c.do(http.MethodPost, "/api/v1/workspaces", "", map[string]any{"name": "x", "nickname": "x", "device": "x", "type": "open"}, nil); err != nil {
				return err
			} else if err := expect(r, http.StatusBadRequest, "invalid"); err != nil {
				return fmt.Errorf("不认识的工作区类型：%w", err)
			}
			r, err = s.c.do(http.MethodPost, "/api/v1/workspaces", "", body, nil)
			if err != nil {
				return err
			}
			if err := expect(r, http.StatusCreated, ""); err != nil {
				return fmt.Errorf("建保密类型的工作区：%w", err)
			}
			var secret struct {
				Workspace struct {
					InviteCode string `json:"invite_code"`
				} `json:"workspace"`
			}
			if err := r.json(&secret); err != nil {
				return err
			}
			if p, err = look(secret.Workspace.InviteCode); err != nil {
				return err
			}
			if p.ViewRows != "all" || p.KeepRows != "none" || p.ExportData == nil || *p.ExportData {
				return fmt.Errorf("保密工作区凭邀请码看到的应是全看、不留、不能导出：%+v", p)
			}
			return nil
		}},
	}
}
