package sqldb

import (
	"context"
	"database/sql"
	"errors"
	"time"

	"github.com/GeoCrew-Dev/GeoCrew/server/internal/store"
	v1 "github.com/GeoCrew-Dev/GeoCrew/server/internal/store/v1"
)

// The leader's record of what members ask the team's model (protocol v1 13.3).

func (v *V1) SetAILogging(ctx context.Context, workspaceID, actor string, enabled bool, days int) (v1.AISettings, bool, error) {
	tx, ws, acc, err := v.begin(ctx, workspaceID)
	if err != nil {
		return v1.AISettings{}, false, err
	}
	defer tx.Rollback()
	if actor != acc.Leader {
		return v1.AISettings{}, false, store.ErrForbidden
	}
	if ws.ArchivedAt != nil {
		return v1.AISettings{}, false, store.ErrArchived
	}
	s, err := v.aiSettings(ctx, tx, ws.ID)
	if err != nil {
		return v1.AISettings{}, false, err
	}
	if days == 0 {
		days = s.LogDays // left out, the days stay as they were (7 at first)
	}
	if days < 1 || days > v1.MaxAILogDays {
		return v1.AISettings{}, false, store.ErrInvalid
	}
	if s.LogEnabled == enabled && s.LogDays == days {
		return s, false, tx.Commit()
	}
	now := v.clock()
	since := any(nil)
	switch {
	case enabled && s.LogSince != nil:
		since = fmtV1Time(*s.LogSince)
	case enabled:
		since = fmtV1Time(now)
	}
	// A workspace that never set a service gets a row that is off, to hold the record's settings.
	if _, err := tx.ExecContext(ctx, `INSERT INTO v1_ai (workspace_id, enabled, base_url, model, api_key, monthly_tokens, max_tokens, updated_at, log_enabled, log_days, log_since)
		VALUES (?,0,'','','',NULL,?,?,?,?,?)
		ON CONFLICT (workspace_id) DO UPDATE SET log_enabled = excluded.log_enabled, log_days = excluded.log_days, log_since = excluded.log_since, updated_at = excluded.updated_at`,
		ws.ID, v1.DefaultAIMaxTokens, fmtV1Time(now), boolInt(enabled), days, since); err != nil {
		return v1.AISettings{}, false, err
	}
	if !enabled {
		if _, err := tx.ExecContext(ctx, `DELETE FROM v1_ai_logs WHERE workspace_id = ?`, ws.ID); err != nil {
			return v1.AISettings{}, false, err
		}
	}
	if err := v.audit(ctx, tx, ws.ID, actor, v1.AuditAILogging, "", map[string]any{"enabled": enabled, "days": days}, now); err != nil {
		return v1.AISettings{}, false, err
	}
	if s, err = v.aiSettings(ctx, tx, ws.ID); err != nil {
		return v1.AISettings{}, false, err
	}
	return s, true, tx.Commit()
}

func (v *V1) AddAILog(ctx context.Context, workspaceID, member string, request, reply []byte) (bool, error) {
	// Kept only if the record is on as it is written: one turned off a moment ago keeps nothing more.
	res, err := v.d.db.ExecContext(ctx, `INSERT INTO v1_ai_logs (workspace_id, id, member_id, at, request, reply)
		SELECT workspace_id, CAST(? AS TEXT), CAST(? AS TEXT), CAST(? AS TEXT), CAST(? AS TEXT), CAST(? AS TEXT) FROM v1_ai WHERE workspace_id = ? AND log_enabled = 1`,
		randHex(12), member, fmtV1Time(v.clock()), string(request), string(reply), workspaceID)
	if err != nil {
		return false, err
	}
	n, err := res.RowsAffected()
	return n == 1, err
}

func (v *V1) AILogs(ctx context.Context, workspaceID, member, before string, limit int) ([]v1.AILog, error) {
	if _, err := v.Workspace(ctx, workspaceID); err != nil {
		return nil, err
	}
	if limit < 1 || limit > v1.MaxAILogPage {
		return nil, store.ErrInvalid
	}
	q, args := `SELECT id, member_id, at, request, reply FROM v1_ai_logs WHERE workspace_id = ?`, []any{workspaceID}
	if member != "" {
		q, args = q+` AND member_id = ?`, append(args, member)
	}
	if before != "" {
		var at string
		err := v.d.db.QueryRowContext(ctx, `SELECT at FROM v1_ai_logs WHERE workspace_id = ? AND id = ?`, workspaceID, before).Scan(&at)
		if errors.Is(err, sql.ErrNoRows) {
			return []v1.AILog{}, nil
		}
		if err != nil {
			return nil, err
		}
		q, args = q+` AND (at < ? OR (at = ? AND id < ?))`, append(args, at, at, before)
	}
	rows, err := v.d.db.QueryContext(ctx, q+` ORDER BY at DESC, id DESC LIMIT ?`, append(args, limit)...)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	out := []v1.AILog{}
	for rows.Next() {
		var e v1.AILog
		var at, req, rep string
		if err := rows.Scan(&e.ID, &e.Member, &at, &req, &rep); err != nil {
			return nil, err
		}
		e.At, e.Request, e.Reply = parseTime(at), []byte(req), []byte(rep)
		out = append(out, e)
	}
	return out, rows.Err()
}

func (v *V1) PruneAILogs(ctx context.Context, now time.Time) (int64, error) {
	rows, err := v.d.db.QueryContext(ctx, `SELECT workspace_id, log_days FROM v1_ai WHERE log_enabled = 1`)
	if err != nil {
		return 0, err
	}
	keep := map[string]int{}
	for rows.Next() {
		var ws string
		var days int
		if err := rows.Scan(&ws, &days); err != nil {
			rows.Close()
			return 0, err
		}
		keep[ws] = days
	}
	rows.Close()
	if err := rows.Err(); err != nil {
		return 0, err
	}
	var n int64
	for ws, days := range keep {
		res, err := v.d.db.ExecContext(ctx, `DELETE FROM v1_ai_logs WHERE workspace_id = ? AND at < ?`, ws, fmtV1Time(now.AddDate(0, 0, -days)))
		if err != nil {
			return n, err
		}
		d, _ := res.RowsAffected()
		n += d
	}
	return n, nil
}
