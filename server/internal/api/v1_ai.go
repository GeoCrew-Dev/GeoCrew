package api

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net"
	"net/http"
	"net/url"
	"strings"
	"time"

	"github.com/GeoCrew-Dev/GeoCrew/server/internal/netguard"
	"github.com/GeoCrew-Dev/GeoCrew/server/internal/store"
	v1 "github.com/GeoCrew-Dev/GeoCrew/server/internal/store/v1"
)

// The team's AI model service (protocol v1 section 13, ADR 0011): the leader
// sets one OpenAI-compatible service, whose key stays here; members' AI
// assistants ask it through these routes, within their monthly tokens.

const (
	aiMaxRequest = 1 << 20 // a member's request
	aiMaxReply   = 4 << 20 // the service's answer
	aiTimeout    = 120 * time.Second
)

// The request fields passed on (protocol 13.2): the model and key are the server's to fill in.
var aiForwarded = []string{"messages", "tools", "tool_choice", "temperature", "top_p"}

func (s *Server) v1AIRoutes(mux *http.ServeMux) {
	ws := "/api/v1/workspaces/{ws}"
	mux.Handle("GET "+ws+"/ai", s.v1Auth(s.v1GetAI))
	mux.Handle("PUT "+ws+"/ai", s.v1Auth(s.v1SetAI))
	mux.Handle("PUT "+ws+"/ai/quotas/{member}", s.v1Auth(s.v1SetAIQuota))
	mux.Handle("POST "+ws+"/ai/chat/completions", s.v1Auth(s.v1AIChat))
	mux.Handle("PUT "+ws+"/ai/logging", s.v1Auth(s.v1SetAILogging))
	mux.Handle("GET "+ws+"/ai/logs", s.v1Auth(s.v1AILogs))
}

// liveAIChanged tells the team to read GET /ai again (protocol 13.3).
const liveAIChanged = "ai_changed"

// aiMonth is the month use counts to, on the server's clock in UTC (protocol 13.1).
func aiMonth(t time.Time) string { return t.UTC().Format("2006-01") }

type aiUsed struct {
	Month    string `json:"month"`
	Requests int64  `json:"requests"`
	Tokens   int64  `json:"tokens"`
}

type aiMemberUse struct {
	Member        string `json:"member"`
	MonthlyTokens *int64 `json:"monthly_tokens"`
	Requests      int64  `json:"requests"`
	Tokens        int64  `json:"tokens"`
}

// aiLogging is the leader's record as everyone is told it (protocol 13.3).
type aiLogging struct {
	Enabled bool       `json:"enabled"`
	Days    int        `json:"days"`
	Since   *time.Time `json:"since"`
}

type aiView struct {
	Enabled       bool      `json:"enabled"`
	Host          string    `json:"host"`
	Model         string    `json:"model"`
	MonthlyTokens *int64    `json:"monthly_tokens"`
	Used          aiUsed    `json:"used"`
	Logging       aiLogging `json:"logging"`
	BaseURL       *string   `json:"base_url,omitempty"`
	KeySet        *bool     `json:"key_set,omitempty"`
	MaxTokens     *int      `json:"max_tokens,omitempty"`
	// TeamMonthly is the team's quota, for the leader, whose own MonthlyTokens may differ.
	TeamMonthly *teamQuota    `json:"team_monthly_tokens,omitempty"`
	Members     []aiMemberUse `json:"members,omitempty"`
}

// v1AIView is the service as member may know it (protocol 13.1): the leader sees
// the address, whether a key is set and everyone's use; no one sees the key.
func (s *Server) v1AIView(ctx context.Context, wsID, member string) (aiView, error) {
	ws, err := s.V1.Workspace(ctx, wsID)
	if err != nil {
		return aiView{}, err
	}
	set, err := s.V1.AISettings(ctx, wsID)
	if err != nil {
		return aiView{}, err
	}
	month := aiMonth(time.Now())
	use, err := s.V1.AIUsage(ctx, wsID, month)
	if err != nil {
		return aiView{}, err
	}
	byMember := map[string]v1.AIUse{}
	for _, u := range use {
		byMember[u.Member] = u
	}
	out := aiView{
		Enabled: set.Enabled && set.Key != "", Host: aiHost(set.BaseURL), Model: set.Model, MonthlyTokens: set.QuotaOf(member),
		Used:    aiUsed{month, byMember[member].Requests, byMember[member].Tokens},
		Logging: aiLogging{set.LogEnabled, set.LogDays, set.LogSince},
	}
	if member == ws.Leader {
		keySet := set.Key != ""
		out.BaseURL, out.KeySet, out.MaxTokens = &set.BaseURL, &keySet, &set.MaxTokens
		out.TeamMonthly = &teamQuota{set.MonthlyTokens}
		members, err := s.V1.Members(ctx, wsID)
		if err != nil {
			return aiView{}, err
		}
		out.Members = []aiMemberUse{}
		for _, m := range members {
			var own *int64
			if q, ok := set.Quotas[m.ID]; ok {
				own = &q
			}
			out.Members = append(out.Members, aiMemberUse{m.ID, own, byMember[m.ID].Requests, byMember[m.ID].Tokens})
		}
	}
	return out, nil
}

// teamQuota is the team's quota as the leader is told it: null for no limit, and still said.
type teamQuota struct{ tokens *int64 }

func (q teamQuota) MarshalJSON() ([]byte, error) { return json.Marshal(q.tokens) }

func aiHost(base string) string {
	if u, err := url.Parse(base); err == nil {
		return u.Hostname()
	}
	return ""
}

func (s *Server) v1GetAI(w http.ResponseWriter, r *http.Request) {
	out, err := s.v1AIView(r.Context(), r.PathValue("ws"), v1Who(r).Member.ID)
	if err != nil {
		s.v1Fail(w, r, err)
		return
	}
	writeJSON(w, http.StatusOK, out)
}

// aiAddress tells why base can not be the service's address (protocol 13.4), or "".
func (s *Server) aiAddress(base string) string {
	u, err := url.Parse(strings.TrimSpace(base))
	if err != nil || u.Host == "" || u.User != nil || u.RawQuery != "" || u.Fragment != "" {
		return "base_url must be an http(s) address with no credentials, query or fragment"
	}
	switch {
	case u.Scheme == "https":
		return ""
	case u.Scheme == "http" && s.AIAllowPrivate:
		return ""
	}
	return "base_url must be https"
}

func (s *Server) v1SetAI(w http.ResponseWriter, r *http.Request) {
	var req struct {
		Enabled       bool    `json:"enabled"`
		BaseURL       string  `json:"base_url"`
		Model         string  `json:"model"`
		Key           *string `json:"key"`
		MonthlyTokens *int64  `json:"monthly_tokens"`
		MaxTokens     int     `json:"max_tokens"`
	}
	if !decode(w, r, &req) {
		return
	}
	if why := s.aiAddress(req.BaseURL); why != "" {
		writeErr(w, http.StatusBadRequest, "invalid", why)
		return
	}
	who := v1Who(r)
	_, err := s.V1.SetAISettings(r.Context(), r.PathValue("ws"), who.Member.ID, v1.AISettingsUpdate{
		Enabled: req.Enabled, BaseURL: strings.TrimSpace(req.BaseURL), Model: req.Model, Key: req.Key, MonthlyTokens: req.MonthlyTokens, MaxTokens: req.MaxTokens,
	})
	if errors.Is(err, store.ErrForbidden) {
		writeErr(w, http.StatusForbidden, "forbidden", "only the leader sets the team's model service")
		return
	}
	if err != nil {
		s.v1Fail(w, r, err)
		return
	}
	s.v1GetAI(w, r)
}

func (s *Server) v1SetAIQuota(w http.ResponseWriter, r *http.Request) {
	var req struct {
		MonthlyTokens *int64 `json:"monthly_tokens"`
	}
	if !decode(w, r, &req) {
		return
	}
	err := s.V1.SetAIQuota(r.Context(), r.PathValue("ws"), v1Who(r).Member.ID, r.PathValue("member"), req.MonthlyTokens)
	if errors.Is(err, store.ErrForbidden) {
		writeErr(w, http.StatusForbidden, "forbidden", "only the leader sets quotas")
		return
	}
	if err != nil {
		s.v1Fail(w, r, err)
		return
	}
	s.v1GetAI(w, r)
}

func (s *Server) v1AIChat(w http.ResponseWriter, r *http.Request) {
	ctx, wsID, member := r.Context(), r.PathValue("ws"), v1Who(r).Member.ID
	body, err := io.ReadAll(http.MaxBytesReader(w, r.Body, aiMaxRequest))
	var tooLarge *http.MaxBytesError
	if errors.As(err, &tooLarge) {
		writeErr(w, http.StatusRequestEntityTooLarge, "too_large", "the request is over 1 MB")
		return
	}
	if err != nil {
		writeErr(w, http.StatusBadRequest, "invalid", "the request did not come whole")
		return
	}
	var in map[string]json.RawMessage
	var messages []json.RawMessage
	if json.Unmarshal(body, &in) != nil || json.Unmarshal(in["messages"], &messages) != nil || len(messages) == 0 {
		writeErr(w, http.StatusBadRequest, "invalid", "a JSON object with a list of messages")
		return
	}
	ws, err := s.V1.Workspace(ctx, wsID)
	if err != nil {
		s.v1Fail(w, r, err)
		return
	}
	if ws.ArchivedAt != nil {
		s.v1Fail(w, r, store.ErrArchived)
		return
	}
	set, err := s.V1.AISettings(ctx, wsID)
	if err != nil {
		s.v1Fail(w, r, err)
		return
	}
	if !set.Enabled || set.Key == "" || s.aiAddress(set.BaseURL) != "" {
		writeErr(w, http.StatusConflict, "ai_off", "the team has no model service on")
		return
	}
	// The quota is looked at before asking: the last request of a month may go a little over (protocol 13.2).
	month := aiMonth(time.Now())
	if q := set.QuotaOf(member); q != nil {
		use, err := s.V1.AIUsage(ctx, wsID, month)
		if err != nil {
			s.v1Fail(w, r, err)
			return
		}
		var used int64
		for _, u := range use {
			if u.Member == member {
				used = u.Tokens
			}
		}
		if used >= *q {
			writeErr(w, http.StatusTooManyRequests, "quota_exceeded", "this month's tokens are used up")
			return
		}
	}
	out := map[string]any{"model": set.Model}
	for _, k := range aiForwarded {
		if v, ok := in[k]; ok {
			out[k] = v
		}
	}
	maxTokens := set.MaxTokens
	var asked int
	if json.Unmarshal(in["max_tokens"], &asked) == nil && asked > 0 && asked < maxTokens {
		maxTokens = asked
	}
	out["max_tokens"] = maxTokens
	forward, _ := json.Marshal(out)
	reply, status, err := s.aiAsk(ctx, set, forward)
	if err != nil {
		s.logger().Warn("ai: upstream", "host", aiHost(set.BaseURL), "err", err)
		writeErr(w, http.StatusBadGateway, "upstream", "the model service cannot be reached")
		return
	}
	var answer struct {
		Usage *struct {
			Prompt     int64 `json:"prompt_tokens"`
			Completion int64 `json:"completion_tokens"`
		} `json:"usage"`
	}
	if status != http.StatusOK || json.Unmarshal(reply, &answer) != nil {
		writeErr(w, http.StatusBadGateway, "upstream", fmt.Sprintf("the model service answered %d", status))
		return
	}
	var tokens int64
	if answer.Usage != nil {
		tokens = answer.Usage.Prompt + answer.Usage.Completion
	}
	if err := s.V1.AddAIUse(context.WithoutCancel(ctx), wsID, member, month, tokens); err != nil {
		s.logger().Warn("ai: usage", "err", err)
	}
	// The leader's record, when on (protocol 13.3); every answer says whether it was kept.
	logged := "0"
	if set.LogEnabled {
		kept, err := s.V1.AddAILog(context.WithoutCancel(ctx), wsID, member, aiLogRequest(in), reply)
		if err != nil {
			s.logger().Warn("ai: record", "err", err)
		}
		if kept {
			logged = "1"
		}
	}
	w.Header().Set("X-GeoCrew-AI-Logged", logged)
	w.Header().Set("Content-Type", "application/json")
	w.WriteHeader(http.StatusOK)
	w.Write(reply)
}

// aiAsk posts body to the service and reads its answer, at most aiMaxReply bytes.
func (s *Server) aiAsk(ctx context.Context, set v1.AISettings, body []byte) ([]byte, int, error) {
	req, err := http.NewRequestWithContext(ctx, http.MethodPost, strings.TrimRight(set.BaseURL, "/")+"/chat/completions", bytes.NewReader(body))
	if err != nil {
		return nil, 0, err
	}
	req.Header.Set("Authorization", "Bearer "+set.Key)
	req.Header.Set("Content-Type", "application/json")
	resp, err := s.aiClient().Do(req)
	if err != nil {
		return nil, 0, err
	}
	defer resp.Body.Close()
	reply, err := io.ReadAll(io.LimitReader(resp.Body, aiMaxReply+1))
	if err != nil {
		return nil, 0, err
	}
	if len(reply) > aiMaxReply {
		return nil, 0, errors.New("the answer is over 4 MB")
	}
	return reply, resp.StatusCode, nil
}

// aiClient is the client the service is asked with: unless the operator allows
// private addresses, one that connects to public addresses only, checked on the
// address it dials (a name that resolves to the server's own network is
// refused too), with no proxy from the environment and no redirects followed
// (protocol 13.4).
func (s *Server) aiClient() *http.Client {
	s.aiOnce.Do(func() {
		if s.AIClient != nil {
			s.aiHTTP = s.AIClient
			return
		}
		dialer := &net.Dialer{Timeout: 10 * time.Second, Control: netguard.Control(s.AIAllowPrivate, "model service")}
		s.aiHTTP = &http.Client{
			Timeout:       aiTimeout,
			CheckRedirect: func(*http.Request, []*http.Request) error { return http.ErrUseLastResponse },
			Transport: &http.Transport{
				DialContext:           dialer.DialContext,
				TLSHandshakeTimeout:   10 * time.Second,
				ResponseHeaderTimeout: aiTimeout,
				MaxIdleConnsPerHost:   4,
			},
		}
	})
	return s.aiHTTP
}
