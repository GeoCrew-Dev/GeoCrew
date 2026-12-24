package main

import (
	"encoding/json"
	"fmt"
	"net/http"
	"slices"
	"strings"
	"time"
)

// v1MCPChecks cover AI links and the MCP endpoint (v1 section 18) in the
// workspace v1Checks made, on a layer of their own.
func (s *suite) v1MCPChecks() []check {
	layer, name, row := randomID(), "一致性 MCP "+randomID()[:6], randomID()
	var reads, writes string // tokens
	ready := func() error {
		if s.v1 == nil || s.v1.member == "" {
			return skipped("没有建好 v1 的测试工作区")
		}
		if !s.v1.caps["mcp"] {
			return skipped("服务端未声明能力 mcp")
		}
		return nil
	}
	post := func(path, token string, body any, status int, code string, into any) error {
		r, err := s.c.do(http.MethodPost, v1Path(s.v1.ws, path), token, body, nil)
		if err != nil {
			return err
		}
		if err := expect(r, status, code); err != nil || into == nil {
			return err
		}
		return r.json(into)
	}
	turn := func(token string, on bool, status int) error {
		r, err := s.c.do(http.MethodPut, v1Path(s.v1.ws, "/ai-links/write"), token, map[string]any{"on": on}, nil)
		if err != nil {
			return err
		}
		return expect(r, status, "")
	}
	type rpcAnswer struct {
		Result json.RawMessage `json:"result"`
		Error  *struct {
			Code int `json:"code"`
		} `json:"error"`
	}
	rpc := func(token, method string, params any) (rpcAnswer, error) {
		var a rpcAnswer
		return a, post("/mcp", token, map[string]any{"jsonrpc": "2.0", "id": 1, "method": method, "params": params}, http.StatusOK, "", &a)
	}
	// call runs a tool; wrong is what the model is told when it does not work.
	call := func(token, tool string, args, into any) (wrong string, err error) {
		a, err := rpc(token, "tools/call", map[string]any{"name": tool, "arguments": args})
		if err != nil {
			return "", err
		}
		var out struct {
			Content []struct {
				Text string `json:"text"`
			} `json:"content"`
			Data    json.RawMessage `json:"structuredContent"`
			IsError bool            `json:"isError"`
		}
		if a.Error != nil || json.Unmarshal(a.Result, &out) != nil || len(out.Content) != 1 {
			return "", fmt.Errorf("%s 没有给出结果：%s", tool, a.Result)
		}
		if out.IsError {
			return out.Content[0].Text, nil
		}
		return "", json.Unmarshal(out.Data, into)
	}
	tools := func(token string) ([]string, error) {
		a, err := rpc(token, "tools/list", nil)
		if err != nil {
			return nil, err
		}
		var out struct {
			Tools []struct {
				Name        string          `json:"name"`
				Annotations map[string]bool `json:"annotations"`
			} `json:"tools"`
		}
		if err := json.Unmarshal(a.Result, &out); err != nil {
			return nil, err
		}
		names := []string{}
		for _, t := range out.Tools {
			if t.Annotations["readOnlyHint"] == (t.Name == "give_task") {
				return nil, fmt.Errorf("%s 的 readOnlyHint 不对", t.Name)
			}
			names = append(names, t.Name)
		}
		return names, nil
	}
	type link struct {
		Link struct {
			ID string `json:"id"`
		} `json:"link"`
		Token string `json:"token"`
		Path  string `json:"path"`
	}
	return []check{
		{section: "v1 §18.1 §18.3", name: "AI 链接：令牌只在 MCP 的地址上有效，设备令牌在那里没用，作废马上失效", v1: true, run: func() error {
			if err := ready(); err != nil {
				return err
			}
			if err := post("/ai-links", s.v1.leader, map[string]any{"name": "一致性检查", "days": 31}, http.StatusBadRequest, "invalid", nil); err != nil {
				return fmt.Errorf("31 天：%w", err)
			}
			var l, gone link
			for _, x := range []*link{&l, &gone} {
				if err := post("/ai-links", s.v1.leader, map[string]any{"name": "一致性检查"}, http.StatusCreated, "", x); err != nil {
					return err
				}
			}
			reads = l.Token
			if l.Path != v1Path(s.v1.ws, "/mcp") {
				return fmt.Errorf("path 不对：%s", l.Path)
			}
			ping := map[string]any{"jsonrpc": "2.0", "id": 1, "method": "ping"}
			if err := post("/mcp", s.v1.leader, ping, http.StatusUnauthorized, "unauthorized", nil); err != nil {
				return fmt.Errorf("设备令牌：%w", err)
			}
			r, err := s.c.do(http.MethodGet, v1Path(s.v1.ws, "/ai-links"), l.Token, nil, nil)
			if err != nil {
				return err
			}
			if err := expect(r, http.StatusUnauthorized, "unauthorized"); err != nil {
				return fmt.Errorf("AI 链接的令牌用在别处：%w", err)
			}
			if r, err = s.c.do(http.MethodGet, v1Path(s.v1.ws, "/ai-links"), s.v1.leader, nil, nil); err != nil {
				return err
			}
			if err := expect(r, http.StatusOK, ""); err != nil {
				return err
			}
			if !strings.Contains(string(r.body), gone.Link.ID) || strings.Contains(string(r.body), l.Token) {
				return fmt.Errorf("列表里应有链接、没有令牌：%s", clip(r.body))
			}
			if r, err = s.c.do(http.MethodDelete, v1Path(s.v1.ws, "/ai-links/"+gone.Link.ID), s.v1.leader, nil, nil); err != nil {
				return err
			}
			if err := expect(r, http.StatusNoContent, ""); err != nil {
				return err
			}
			return post("/mcp", gone.Token, ping, http.StatusUnauthorized, "unauthorized", nil)
		}},
		{section: "v1 §18.3 §18.4", name: "MCP：初始化、通知 202、不支持批量；按条件查到刚提交的要素，经纬度换算对", v1: true, run: func() error {
			if err := ready(); err != nil {
				return err
			}
			if reads == "" {
				return skipped("没有建好 AI 链接")
			}
			a, err := rpc(reads, "initialize", map[string]any{"protocolVersion": "2025-06-18", "capabilities": map[string]any{}, "clientInfo": map[string]any{"name": "conformance", "version": "0"}})
			if err != nil {
				return err
			}
			if !strings.Contains(string(a.Result), `"2025-06-18"`) {
				return fmt.Errorf("initialize 应返回 protocolVersion 2025-06-18：%s", a.Result)
			}
			if err := post("/mcp", reads, map[string]any{"jsonrpc": "2.0", "method": "notifications/initialized"}, http.StatusAccepted, "", nil); err != nil {
				return fmt.Errorf("通知：%w", err)
			}
			r, err := s.c.do(http.MethodPost, v1Path(s.v1.ws, "/mcp"), reads, []any{}, nil)
			if err != nil {
				return err
			}
			if r.status != http.StatusBadRequest {
				return fmt.Errorf("批量应返回 400，收到 %d", r.status)
			}
			if a, err = rpc(reads, "resources/list", nil); err != nil {
				return err
			} else if a.Error == nil || a.Error.Code != -32601 {
				return fmt.Errorf("没有的方法应返回 -32601")
			}
			if r, err = s.c.do(http.MethodPost, v1Path(s.v1.ws, "/layers"), s.v1.leader, map[string]any{"id": layer, "name": name, "geometry_type": "Point", "crs": "EPSG:4547",
				"fields": []map[string]any{{"id": "dip", "name": "倾角", "type": "integer"}, {"id": "au", "name": "Au", "type": "string"}}}, nil); err != nil {
				return err
			}
			if r.status/100 != 2 {
				return expect(r, http.StatusCreated, "")
			}
			now := time.Now().UTC()
			field := func(v any) map[string]any { return map[string]any{"value": v, "edited_at": now} }
			if err := post("/rows", s.v1.leader, map[string]any{"client_now": now, "changes": []any{map[string]any{"id": randomID(), "layer": layer, "row": row, "base_seq": 0, "set": map[string]any{
				"geom": field(map[string]any{"type": "Point", "coordinates": []float64{519160, 3397700}}), "dip": field(75), "au": field("<0.05")}}}}, http.StatusOK, "", nil); err != nil {
				return err
			}
			type found struct {
				Matched  int `json:"matched"`
				Features []struct {
					ID     string         `json:"id"`
					Lon    float64        `json:"lon"`
					Lat    float64        `json:"lat"`
					Values map[string]any `json:"values"`
				} `json:"features"`
			}
			for _, x := range []struct {
				field, is string
				value     any
				want      int
			}{{"倾角", ">", 60, 1}, {"倾角", "<", 60, 0}, {"Au", "<", 1, 0}, {"Au", "contains", "0.05", 1}} {
				var got found
				wrong, err := call(reads, "find_features", map[string]any{"layer": name, "where": []any{map[string]any{"field": x.field, "is": x.is, "value": x.value}}}, &got)
				if err != nil || wrong != "" {
					return fmt.Errorf("find_features：%s %w", wrong, err)
				}
				if got.Matched != x.want {
					return fmt.Errorf("%s %s %v 应查到 %d 条，查到 %d 条", x.field, x.is, x.value, x.want, got.Matched)
				}
				// EPSG:4547 x 519160 y 3397700, by PROJ 9.
				if x.want == 1 && (got.Features[0].ID != row || got.Features[0].Lon < 114.1999 || got.Features[0].Lon > 114.2001 || got.Features[0].Lat < 30.6996 || got.Features[0].Lat > 30.6998) {
					return fmt.Errorf("要素不对：%+v", got.Features[0])
				}
			}
			if wrong, err := call(reads, "find_features", map[string]any{"layer": "没有的图层"}, nil); err != nil {
				return err
			} else if !strings.Contains(wrong, name) {
				return fmt.Errorf("没有的图层应说有哪些：%q", wrong)
			}
			return nil
		}},
		{section: "v1 §18.2 §18.4", name: "MCP 写操作：默认关，组长打开、链接也要了才能派任务；重来一次不派第二个，取消了的能重新派；关掉马上只能读", v1: true, run: func() error {
			if err := ready(); err != nil {
				return err
			}
			if err := post("/ai-links", s.v1.leader, map[string]any{"name": "一致性检查", "write": true}, http.StatusConflict, "ai_write_off", nil); err != nil {
				return fmt.Errorf("没打开就建能写的：%w", err)
			}
			if err := turn(s.v1.member, true, http.StatusForbidden); err != nil {
				return fmt.Errorf("组员打开：%w", err)
			}
			if err := turn(s.v1.leader, true, http.StatusOK); err != nil {
				return err
			}
			defer func() { _ = turn(s.v1.leader, false, http.StatusOK) }()
			var l link
			if err := post("/ai-links", s.v1.leader, map[string]any{"name": "一致性检查", "write": true}, http.StatusCreated, "", &l); err != nil {
				return err
			}
			writes = l.Token
			var team struct {
				Members []string `json:"members"`
				LinkOf  string   `json:"link_of"`
			}
			if wrong, err := call(writes, "list_layers", nil, &team); err != nil || wrong != "" {
				return fmt.Errorf("list_layers：%s %w", wrong, err)
			}
			if reads != "" {
				if names, err := tools(reads); err != nil {
					return err
				} else if slices.Contains(names, "give_task") {
					return fmt.Errorf("只读的链接列出了写工具")
				}
			}
			var first, again struct {
				Before bool `json:"given_before"`
				Task   struct {
					ID string `json:"id"`
				} `json:"task"`
			}
			task := map[string]any{"text": "一致性检查 " + randomID()[:6], "to": []string{team.LinkOf}, "lon": 114.2, "lat": 30.7}
			for _, into := range []any{&first, &again} {
				if wrong, err := call(writes, "give_task", task, into); err != nil || wrong != "" {
					return fmt.Errorf("give_task：%s %w", wrong, err)
				}
			}
			if first.Before || !again.Before || first.Task.ID == "" || first.Task.ID != again.Task.ID {
				return fmt.Errorf("同一个任务重来应返回原来的：%+v %+v", first, again)
			}
			gone, err := s.c.do(http.MethodPatch, v1Path(s.v1.ws, "/tasks/"+first.Task.ID), s.v1.leader, map[string]any{"cancelled": true, "base_version": 1}, nil)
			if err != nil {
				return err
			}
			if gone.status != http.StatusOK {
				return expect(gone, http.StatusOK, "")
			}
			var anew struct {
				Before bool `json:"given_before"`
				Task   struct {
					ID string `json:"id"`
				} `json:"task"`
			}
			if wrong, err := call(writes, "give_task", task, &anew); err != nil || wrong != "" {
				return fmt.Errorf("取消以后再派：%s %w", wrong, err)
			}
			if anew.Before || anew.Task.ID == first.Task.ID {
				return fmt.Errorf("取消了的任务再派一次，应是新的：%+v", anew)
			}
			late := map[string]any{"text": "一致性检查", "to": []string{team.LinkOf}, "lon": 114.2, "lat": 30.7, "due": "2020-01-01"}
			if wrong, err := call(writes, "give_task", late, nil); err != nil || wrong == "" {
				return fmt.Errorf("截止时间已经过去的任务应不收：%w", err)
			}
			if err := turn(s.v1.leader, false, http.StatusOK); err != nil {
				return err
			}
			a, err := rpc(writes, "tools/call", map[string]any{"name": "give_task", "arguments": task})
			if err != nil {
				return err
			}
			if a.Error == nil && !strings.Contains(string(a.Result), `"isError":true`) {
				return fmt.Errorf("关掉以后还能派：%s", a.Result)
			}
			return nil
		}},
	}
}
