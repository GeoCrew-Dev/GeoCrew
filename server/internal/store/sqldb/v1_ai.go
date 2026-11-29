package sqldb

import (
	"context"
	"database/sql"
	"errors"
	"net/url"
	"strings"

	"github.com/GeoCrew-Dev/GeoCrew/server/internal/store"
	v1 "github.com/GeoCrew-Dev/GeoCrew/server/internal/store/v1"
)

// The team's AI model service (protocol v1 section 13).

func (v *V1) AISettings(ctx context.Context, workspaceID string) (v1.AISettings, error) {
	if _, err := v.Workspace(ctx, workspaceID); err != nil {
		return v1.AISettings{}, err
	}
	return v.aiSettings(ctx, v.d.db, workspaceID)
}

func (v *V1) aiSettings(ctx context.Context, q querier, workspaceID string) (v1.AISettings, error) {
	s := v1.AISettings{MaxTokens: v1.DefaultAIMaxTokens, Quotas: map[string]int64{}, LogDays: v1.DefaultAILogDays}
	var enabled, logEnabled int
	var monthly sql.NullInt64
	var since sql.NullString
	err := q.QueryRowContext(ctx, `SELECT enabled, base_url, model, api_key, monthly_tokens, max_tokens, log_enabled, log_days, log_since FROM v1_ai WHERE workspace_id = ?`, workspaceID).
		Scan(&enabled, &s.BaseURL, &s.Model, &s.Key, &monthly, &s.MaxTokens, &logEnabled, &s.LogDays, &since)
	if err != nil && !errors.Is(err, sql.ErrNoRows) {
		return s, err
	}
	s.Enabled, s.LogEnabled = enabled != 0, logEnabled != 0
	if since.Valid && s.LogEnabled {
		t := parseTime(since.String)
		s.LogSince = &t
	}
	if monthly.Valid {
		m := monthly.Int64
		s.MonthlyTokens = &m
	}
	rows, err := q.QueryContext(ctx, `SELECT member_id, monthly_tokens FROM v1_ai_quotas WHERE workspace_id = ?`, workspaceID)
	if err != nil {
		return s, err
	}
	defer rows.Close()
	for rows.Next() {
		var m string
		var t int64
		if err := rows.Scan(&m, &t); err != nil {
			return s, err
		}
		s.Quotas[m] = t
	}
	return s, rows.Err()
}

func (v *V1) SetAISettings(ctx context.Context, workspaceID, actor string, u v1.AISettingsUpdate) (v1.AISettings, error) {
	tx, ws, acc, err := v.begin(ctx, workspaceID)
	if err != nil {
		return v1.AISettings{}, err
	}
	defer tx.Rollback()
	// The leader alone: the setting decides where members' words go (protocol 13.1).
	if actor != acc.Leader {
		return v1.AISettings{}, store.ErrForbidden
	}
	s, err := v.aiSettings(ctx, tx, ws.ID)
	if err != nil {
		return v1.AISettings{}, err
	}
	s.Enabled, s.BaseURL, s.Model, s.MonthlyTokens = u.Enabled, strings.TrimSpace(u.BaseURL), strings.TrimSpace(u.Model), u.MonthlyTokens
	if u.Key != nil {
		s.Key = strings.TrimSpace(*u.Key)
	}
	s.MaxTokens = u.MaxTokens
	if s.MaxTokens == 0 {
		s.MaxTokens = v1.DefaultAIMaxTokens
	}
	if s.Model == "" || len(s.Model) > 200 || len(s.BaseURL) > 500 || len(s.Key) > 500 ||
		s.MaxTokens < 1 || s.MaxTokens > v1.MaxAIMaxTokens || (s.MonthlyTokens != nil && *s.MonthlyTokens < 0) || (s.Enabled && s.Key == "") {
		return v1.AISettings{}, store.ErrInvalid
	}
	var monthly any
	if s.MonthlyTokens != nil {
		monthly = *s.MonthlyTokens
	}
	if _, err := tx.ExecContext(ctx, `INSERT INTO v1_ai (workspace_id, enabled, base_url, model, api_key, monthly_tokens, max_tokens, updated_at) VALUES (?,?,?,?,?,?,?,?)
		ON CONFLICT (workspace_id) DO UPDATE SET enabled = excluded.enabled, base_url = excluded.base_url, model = excluded.model, api_key = excluded.api_key,
		monthly_tokens = excluded.monthly_tokens, max_tokens = excluded.max_tokens, updated_at = excluded.updated_at`,
		ws.ID, boolInt(s.Enabled), s.BaseURL, s.Model, s.Key, monthly, s.MaxTokens, fmtV1Time(v.clock())); err != nil {
		return v1.AISettings{}, err
	}
	host := ""
	if p, err := url.Parse(s.BaseURL); err == nil {
		host = p.Host
	}
	// The host and model only: the key is no one's to read, the log's neither.
	if err := v.audit(ctx, tx, ws.ID, actor, v1.AuditAISettings, "", map[string]any{"enabled": s.Enabled, "host": host, "model": s.Model}, v.clock()); err != nil {
		return v1.AISettings{}, err
	}
	return s, tx.Commit()
}

func (v *V1) SetAIQuota(ctx context.Context, workspaceID, actor, member string, tokens *int64) error {
	tx, ws, acc, err := v.begin(ctx, workspaceID)
	if err != nil {
		return err
	}
	defer tx.Rollback()
	if actor != acc.Leader {
		return store.ErrForbidden
	}
	if !isMember(acc, member) {
		return store.ErrNotFound
	}
	if tokens != nil && *tokens < 0 {
		return store.ErrInvalid
	}
	if tokens == nil {
		_, err = tx.ExecContext(ctx, `DELETE FROM v1_ai_quotas WHERE workspace_id = ? AND member_id = ?`, ws.ID, member)
	} else {
		_, err = tx.ExecContext(ctx, `INSERT INTO v1_ai_quotas (workspace_id, member_id, monthly_tokens) VALUES (?,?,?)
			ON CONFLICT (workspace_id, member_id) DO UPDATE SET monthly_tokens = excluded.monthly_tokens`, ws.ID, member, *tokens)
	}
	if err != nil {
		return err
	}
	detail := map[string]any{"monthly_tokens": nil}
	if tokens != nil {
		detail["monthly_tokens"] = *tokens
	}
	if err := v.audit(ctx, tx, ws.ID, actor, v1.AuditAIQuota, member, detail, v.clock()); err != nil {
		return err
	}
	return tx.Commit()
}

func (v *V1) AIUsage(ctx context.Context, workspaceID, month string) ([]v1.AIUse, error) {
	rows, err := v.d.db.QueryContext(ctx, `SELECT member_id, requests, tokens FROM v1_ai_usage WHERE workspace_id = ? AND month = ? ORDER BY member_id`, workspaceID, month)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	out := []v1.AIUse{}
	for rows.Next() {
		var u v1.AIUse
		if err := rows.Scan(&u.Member, &u.Requests, &u.Tokens); err != nil {
			return nil, err
		}
		out = append(out, u)
	}
	return out, rows.Err()
}

func (v *V1) AddAIUse(ctx context.Context, workspaceID, member, month string, tokens int64) error {
	if tokens < 0 {
		tokens = 0
	}
	_, err := v.d.db.ExecContext(ctx, `INSERT INTO v1_ai_usage (workspace_id, member_id, month, requests, tokens) VALUES (?,?,?,1,?)
		ON CONFLICT (workspace_id, member_id, month) DO UPDATE SET requests = v1_ai_usage.requests + 1, tokens = v1_ai_usage.tokens + excluded.tokens`,
		workspaceID, member, month, tokens)
	return err
}
