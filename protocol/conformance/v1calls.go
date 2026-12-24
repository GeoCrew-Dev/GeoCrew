package main

import (
	"fmt"
	"net/http"
	"time"
)

// v1CallChecks cover calls for help, roll calls and outings (v1 11.6) in the
// workspace v1Checks made.
func (s *suite) v1CallChecks() []check {
	ready := func() error {
		if s.v1 == nil || s.v1.member == "" {
			return skipped("没有建好 v1 的测试工作区")
		}
		if !s.v1.caps["calls"] {
			return skipped("服务端未声明能力 calls")
		}
		return nil
	}
	type message struct {
		ID      string `json:"id"`
		Channel string `json:"channel"`
		Author  string `json:"author"`
		Ref     *struct {
			Kind string  `json:"kind"`
			Lon  float64 `json:"lon"`
		} `json:"ref"`
		Call *struct {
			Kind    string  `json:"kind"`
			EndedAt *string `json:"ended_at"`
			EndedBy *string `json:"ended_by"`
			Answers []struct {
				Member string `json:"member"`
				State  string `json:"state"`
			} `json:"answers"`
			Waiting []string `json:"waiting"`
		} `json:"call"`
	}
	// do sends body and reads the message answered.
	do := func(method, path, token string, body any, status int, code string) (message, error) {
		var m message
		r, err := s.c.do(method, v1Path(s.v1.ws, path), token, body, nil)
		if err != nil {
			return m, err
		}
		if err := expect(r, status, code); err != nil || code != "" {
			return m, err
		}
		if err := r.json(&m); err != nil {
			return m, err
		}
		if m.Call == nil || m.Channel != "lobby" {
			return m, fmt.Errorf("应该是大厅里带 call 的消息：%s", clip(r.body))
		}
		return m, nil
	}
	return []check{
		{section: "v1 §11.6", name: "求助：同一个 id 重发只算一条，队友回应，没结束的删不掉", v1: true, run: func() error {
			if err := ready(); err != nil {
				return err
			}
			id := randomID()
			call := map[string]any{"id": id, "kind": "help", "place": map[string]any{"lon": 116.391, "lat": 39.907, "accuracy": 8}}
			m, err := do(http.MethodPost, "/calls", s.v1.member, call, http.StatusCreated, "")
			if err != nil {
				return err
			}
			if m.Call.Kind != "help" || m.Ref == nil || m.Ref.Kind != "place" || m.Ref.Lon != 116.391 {
				return fmt.Errorf("位置也要写进消息的 ref：%+v", m)
			}
			if _, err := do(http.MethodPost, "/calls", s.v1.member, call, http.StatusOK, ""); err != nil {
				return fmt.Errorf("重发：%w", err)
			}
			for _, state := range []string{"coming", "seen"} {
				if m, err = do(http.MethodPut, "/calls/"+id+"/answer", s.v1.leader, map[string]any{"state": state}, http.StatusOK, ""); err != nil {
					return err
				}
			}
			if len(m.Call.Answers) != 1 || m.Call.Answers[0].Member != s.v1.leaderID || m.Call.Answers[0].State != "coming" {
				return fmt.Errorf("“看到了”不该盖掉“正在过去”：%+v", m.Call.Answers)
			}
			if _, err := do(http.MethodPut, "/calls/"+id+"/answer", s.v1.member, map[string]any{"state": "coming"}, http.StatusBadRequest, "invalid"); err != nil {
				return fmt.Errorf("自己回应自己的求助：%w", err)
			}
			r, err := s.c.do(http.MethodDelete, v1Path(s.v1.ws, "/channels/lobby/messages/"+id), s.v1.leader, nil, nil)
			if err != nil {
				return err
			}
			if err := expect(r, http.StatusConflict, "open_call"); err != nil {
				return fmt.Errorf("删没结束的求助：%w", err)
			}
			if m, err = do(http.MethodPost, "/calls/"+id+"/end", s.v1.leader, map[string]any{}, http.StatusOK, ""); err != nil {
				return err
			}
			if m.Call.EndedAt == nil || m.Call.EndedBy == nil || *m.Call.EndedBy != s.v1.leaderID {
				return fmt.Errorf("结束后应写明时间和人：%+v", m.Call)
			}
			return nil
		}},
		{section: "v1 §11.6", name: "点名：没回的在 waiting 里，回了就去掉；要有 due", v1: true, run: func() error {
			if err := ready(); err != nil {
				return err
			}
			id, due := randomID(), time.Now().UTC().Add(time.Hour).Truncate(time.Second)
			if _, err := do(http.MethodPost, "/calls", s.v1.leader, map[string]any{"id": randomID(), "kind": "rollcall"}, http.StatusBadRequest, "invalid"); err != nil {
				return fmt.Errorf("没有 due 的点名：%w", err)
			}
			m, err := do(http.MethodPost, "/calls", s.v1.leader, map[string]any{"id": id, "kind": "rollcall", "text": "报平安", "due": due}, http.StatusCreated, "")
			if err != nil {
				return err
			}
			has := func(m message) bool {
				for _, w := range m.Call.Waiting {
					if w == s.v1.memberID {
						return true
					}
				}
				return false
			}
			if !has(m) {
				return fmt.Errorf("还没回的组员应该在 waiting 里：%v", m.Call.Waiting)
			}
			if m, err = do(http.MethodPut, "/calls/"+id+"/answer", s.v1.member, map[string]any{"state": "here"}, http.StatusOK, ""); err != nil {
				return err
			}
			if has(m) || len(m.Call.Answers) != 1 {
				return fmt.Errorf("回了就不该还在 waiting 里：%+v", m.Call)
			}
			if _, err := do(http.MethodPost, "/calls/"+id+"/end", s.v1.member, map[string]any{}, http.StatusForbidden, "forbidden"); err != nil {
				return fmt.Errorf("组员结束组长的点名：%w", err)
			}
			_, err = do(http.MethodPost, "/calls/"+id+"/end", s.v1.leader, map[string]any{}, http.StatusOK, "")
			return err
		}},
		{section: "v1 §11.6", name: "外出报备：没回来的在 GET /calls 里，组长能替人报平安", v1: true, run: func() error {
			if err := ready(); err != nil {
				return err
			}
			id := randomID()
			out := map[string]any{"id": id, "kind": "outing", "text": "去北坡看断层", "due": time.Now().UTC().Add(8 * 24 * time.Hour)}
			if _, err := do(http.MethodPost, "/calls", s.v1.member, out, http.StatusBadRequest, "invalid"); err != nil {
				return fmt.Errorf("八天后才回来：%w", err)
			}
			out["due"] = time.Now().UTC().Add(time.Hour)
			if _, err := do(http.MethodPost, "/calls", s.v1.member, out, http.StatusCreated, ""); err != nil {
				return err
			}
			r, err := s.c.do(http.MethodGet, v1Path(s.v1.ws, "/calls"), s.v1.leader, nil, nil)
			if err != nil {
				return err
			}
			if err := expect(r, http.StatusOK, ""); err != nil {
				return err
			}
			var list struct {
				Calls []message `json:"calls"`
			}
			if err := r.json(&list); err != nil {
				return err
			}
			found := false
			for _, m := range list.Calls {
				found = found || m.ID == id && m.Call != nil && m.Call.EndedAt == nil
			}
			if !found {
				return fmt.Errorf("在外的人不在 GET /calls 里")
			}
			if _, err := do(http.MethodPut, "/calls/"+id+"/answer", s.v1.leader, map[string]any{"state": "seen"}, http.StatusBadRequest, "invalid"); err != nil {
				return fmt.Errorf("外出没有回应：%w", err)
			}
			_, err = do(http.MethodPost, "/calls/"+id+"/end", s.v1.leader, map[string]any{}, http.StatusOK, "")
			return err
		}},
	}
}
