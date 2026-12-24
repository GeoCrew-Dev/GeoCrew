package sqldb

import (
	"context"
	"database/sql"
	"encoding/json"
	"errors"
	"slices"
	"time"

	"github.com/GeoCrew-Dev/GeoCrew/server/internal/perm"
	"github.com/GeoCrew-Dev/GeoCrew/server/internal/store"
	v1 "github.com/GeoCrew-Dev/GeoCrew/server/internal/store/v1"
)

// AI links (protocol v1 section 18).

const aiLinkCols = `id, member_id, name, can_write, created_at, expires_at, used_at`

func scanAILink(r rowScanner) (v1.AILink, error) {
	var l v1.AILink
	var write int
	var created, expires, used string
	if err := r.Scan(&l.ID, &l.Member, &l.Name, &write, &created, &expires, &used); err != nil {
		return l, err
	}
	l.Write, l.CreatedAt, l.ExpiresAt = write != 0, parseTime(created), parseTime(expires)
	if used != "" {
		t := parseTime(used)
		l.LastUsedAt = &t
	}
	return l, nil
}

func (v *V1) aiWrite(ctx context.Context, q querier, workspaceID string) (bool, error) {
	var on int
	err := q.QueryRowContext(ctx, `SELECT ai_write FROM v1_workspaces WHERE id = ?`, workspaceID).Scan(&on)
	return on != 0, err
}

func (v *V1) CreateAILink(ctx context.Context, workspaceID, actor, name string, days int, write bool) (v1.AILink, string, error) {
	tx, ws, acc, err := v.begin(ctx, workspaceID)
	if err != nil {
		return v1.AILink{}, "", err
	}
	defer tx.Rollback()
	if !isMember(acc, actor) || !acc.Has(actor, perm.CreateAILinks) {
		return v1.AILink{}, "", store.ErrForbidden
	}
	if ws.ArchivedAt != nil {
		return v1.AILink{}, "", store.ErrArchived
	}
	if days == 0 {
		days = v1.DefaultAILinkDays
	}
	name, err = clean(name, 64)
	if err != nil || days < 1 || days > v1.MaxAILinkDays {
		return v1.AILink{}, "", store.ErrInvalid
	}
	on, err := v.aiWrite(ctx, tx, ws.ID)
	if err != nil {
		return v1.AILink{}, "", err
	}
	if write && !on {
		return v1.AILink{}, "", v1.ErrAIWriteOff
	}
	now := v.clock()
	// Those past their time are of no use to anyone, their hashes neither.
	if _, err := tx.ExecContext(ctx, `DELETE FROM v1_ai_links WHERE workspace_id = ? AND expires_at <= ?`, ws.ID, fmtV1Time(now)); err != nil {
		return v1.AILink{}, "", err
	}
	var n int
	if err := tx.QueryRowContext(ctx, `SELECT COUNT(*) FROM v1_ai_links WHERE workspace_id = ? AND member_id = ?`, ws.ID, actor).Scan(&n); err != nil {
		return v1.AILink{}, "", err
	}
	if n >= v1.MaxAILinks {
		return v1.AILink{}, "", store.ErrInvalid
	}
	l := v1.AILink{ID: randHex(8), Member: actor, Name: name, Write: write, CreatedAt: now, ExpiresAt: now.Add(time.Duration(days) * 24 * time.Hour)}
	token := "ai_" + randHex(24)
	if _, err := tx.ExecContext(ctx, `INSERT INTO v1_ai_links (workspace_id, id, member_id, token_hash, name, can_write, created_at, expires_at) VALUES (?,?,?,?,?,?,?,?)`,
		ws.ID, l.ID, l.Member, hashToken(token), l.Name, boolInt(l.Write), fmtV1Time(l.CreatedAt), fmtV1Time(l.ExpiresAt)); err != nil {
		return v1.AILink{}, "", err
	}
	if err := v.audit(ctx, tx, ws.ID, actor, v1.AuditAILink, l.ID, map[string]any{"name": l.Name, "write": l.Write}, now); err != nil {
		return v1.AILink{}, "", err
	}
	return l, token, tx.Commit()
}

func (v *V1) AILinks(ctx context.Context, workspaceID, actor string) (bool, []v1.AILink, error) {
	acc, err := v.Access(ctx, workspaceID)
	if err != nil {
		return false, nil, err
	}
	if !isMember(acc, actor) {
		return false, nil, store.ErrForbidden
	}
	on, err := v.aiWrite(ctx, v.d.db, workspaceID)
	if err != nil {
		return false, nil, err
	}
	query, args := `SELECT `+aiLinkCols+` FROM v1_ai_links WHERE workspace_id = ? AND expires_at > ?`, []any{workspaceID, fmtV1Time(v.clock())}
	if actor != acc.Leader {
		query, args = query+` AND member_id = ?`, append(args, actor)
	}
	rows, err := v.d.db.QueryContext(ctx, query+` ORDER BY created_at DESC, id`, args...)
	if err != nil {
		return false, nil, err
	}
	defer rows.Close()
	links := []v1.AILink{}
	for rows.Next() {
		l, err := scanAILink(rows)
		if err != nil {
			return false, nil, err
		}
		links = append(links, l)
	}
	return on, links, rows.Err()
}

func (v *V1) DeleteAILink(ctx context.Context, workspaceID, actor, id string) error {
	tx, ws, acc, err := v.begin(ctx, workspaceID)
	if err != nil {
		return err
	}
	defer tx.Rollback()
	l, err := scanAILink(tx.QueryRowContext(ctx, `SELECT `+aiLinkCols+` FROM v1_ai_links WHERE workspace_id = ? AND id = ?`, ws.ID, id))
	if errors.Is(err, sql.ErrNoRows) || err == nil && l.Member != actor && actor != acc.Leader {
		return store.ErrNotFound
	}
	if err != nil {
		return err
	}
	if _, err := tx.ExecContext(ctx, `DELETE FROM v1_ai_links WHERE workspace_id = ? AND id = ?`, ws.ID, id); err != nil {
		return err
	}
	if err := v.audit(ctx, tx, ws.ID, actor, v1.AuditAILinkDelete, id, map[string]any{"name": l.Name, "write": l.Write, "member": l.Member}, v.clock()); err != nil {
		return err
	}
	return tx.Commit()
}

func (v *V1) SetAIWrite(ctx context.Context, workspaceID, actor string, on bool) error {
	tx, ws, acc, err := v.begin(ctx, workspaceID)
	if err != nil {
		return err
	}
	defer tx.Rollback()
	if actor != acc.Leader {
		return store.ErrForbidden
	}
	was, err := v.aiWrite(ctx, tx, ws.ID)
	if err != nil || was == on {
		return err
	}
	if _, err := tx.ExecContext(ctx, `UPDATE v1_workspaces SET ai_write = ? WHERE id = ?`, boolInt(on), ws.ID); err != nil {
		return err
	}
	if err := v.audit(ctx, tx, ws.ID, actor, v1.AuditAIWrite, "", map[string]any{"on": on}, v.clock()); err != nil {
		return err
	}
	return tx.Commit()
}

func (v *V1) UseAILink(ctx context.Context, workspaceID, token string) (v1.AILink, v1.Member, error) {
	if token == "" {
		return v1.AILink{}, v1.Member{}, store.ErrUnauthorized
	}
	now := v.clock()
	l, err := scanAILink(v.d.db.QueryRowContext(ctx, `SELECT `+aiLinkCols+` FROM v1_ai_links WHERE token_hash = ? AND workspace_id = ?`, hashToken(token), workspaceID))
	if errors.Is(err, sql.ErrNoRows) || err == nil && !now.Before(l.ExpiresAt) {
		return v1.AILink{}, v1.Member{}, store.ErrUnauthorized
	}
	if err != nil {
		return v1.AILink{}, v1.Member{}, err
	}
	acc, err := v.Access(ctx, workspaceID)
	if err != nil {
		return v1.AILink{}, v1.Member{}, err
	}
	if !isMember(acc, l.Member) {
		return v1.AILink{}, v1.Member{}, store.ErrUnauthorized
	}
	if !acc.Has(l.Member, perm.CreateAILinks) {
		return v1.AILink{}, v1.Member{}, store.ErrForbidden
	}
	m, err := v.member(ctx, v.d.db, workspaceID, l.Member)
	if err != nil {
		return v1.AILink{}, v1.Member{}, err
	}
	on, err := v.aiWrite(ctx, v.d.db, workspaceID)
	if err != nil {
		return v1.AILink{}, v1.Member{}, err
	}
	l.Write = l.Write && on
	if l.LastUsedAt == nil || now.Sub(*l.LastUsedAt) >= time.Minute {
		if _, err := v.d.db.ExecContext(ctx, `UPDATE v1_ai_links SET used_at = ? WHERE workspace_id = ? AND id = ?`, fmtV1Time(now), workspaceID, l.ID); err != nil {
			return v1.AILink{}, v1.Member{}, err
		}
	}
	return l, m, nil
}

const takePage = 2000

// CountRows implements v1.AIRows.
func (v *V1) CountRows(ctx context.Context, workspaceID, actor string) (map[string]int, error) {
	acc, err := v.Access(ctx, workspaceID)
	if err != nil {
		return nil, err
	}
	if !isMember(acc, actor) {
		return nil, store.ErrForbidden
	}
	rows, err := v.d.db.QueryContext(ctx, `SELECT layer_id, owner, COUNT(*) FROM v1_rows
		WHERE workspace_id = ? AND (deleted = '' OR deleted LIKE ?) GROUP BY layer_id, owner`, workspaceID, `%"value":false%`)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	out := map[string]int{}
	for rows.Next() {
		var layer, owner string
		var n int
		if err := rows.Scan(&layer, &owner, &n); err != nil {
			return nil, err
		}
		if layer != v1.TableAttachments && acc.CanSeeRow(actor, layer, owner) {
			out[layer] += n
		}
	}
	return out, rows.Err()
}

func (v *V1) TakeRows(ctx context.Context, workspaceID, actor, layer string, fn func(v1.Row) error) (perm.Level, error) {
	acc, err := v.Access(ctx, workspaceID)
	if err != nil {
		return perm.None, err
	}
	l, err := v.Layer(ctx, workspaceID, layer)
	if err != nil {
		return perm.None, err
	}
	if !isMember(acc, actor) || isDeleted(l) || acc.Level(actor, perm.ViewLayer, layer) == perm.None {
		return perm.None, store.ErrNotFound
	}
	whose := v1.Takes(acc, actor, layer)
	if whose == perm.None {
		return whose, nil
	}
	query, args := `SELECT `+rowCols+` FROM v1_rows WHERE workspace_id = ? AND layer_id = ? AND (deleted = '' OR deleted LIKE ?)`, []any{workspaceID, layer, `%"value":false%`}
	if whose == perm.Own {
		query, args = query+` AND owner = ?`, append(args, actor)
	}
	query += ` AND id > ? ORDER BY id LIMIT ?`
	// A page at a time, as SQLite answers no one else meanwhile, and fn between them.
	for last := ""; ; {
		rows, err := v.d.db.QueryContext(ctx, query, append(args[:len(args):len(args)], last, takePage)...)
		if err != nil {
			return whose, err
		}
		page := make([]v1.Row, 0, takePage)
		for rows.Next() {
			r, err := scanRow(rows)
			if err != nil {
				rows.Close()
				return whose, err
			}
			page = append(page, r)
		}
		rows.Close()
		if err := rows.Err(); err != nil {
			return whose, err
		}
		for _, r := range page {
			r.Fields = liveFields(l, r.Fields)
			if err := fn(r); err != nil {
				return whose, err
			}
		}
		if len(page) < takePage {
			return whose, nil
		}
		last = page[len(page)-1].ID
	}
}

func (v *V1) RowFiles(ctx context.Context, workspaceID, row string) ([]v1.RowFile, error) {
	rows, err := v.d.db.QueryContext(ctx, `SELECT `+rowCols+` FROM v1_rows WHERE workspace_id = ? AND layer_id = ? AND (deleted = '' OR deleted LIKE ?) AND fields LIKE ? ORDER BY seq`,
		workspaceID, v1.TableAttachments, `%"value":false%`, `%"`+row+`"%`)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	out := []v1.RowFile{}
	for rows.Next() {
		r, err := scanRow(rows)
		if err != nil {
			return nil, err
		}
		if jsonString(r.Fields["target_row"].Value) != row {
			continue
		}
		f := v1.RowFile{Name: jsonString(r.Fields["name"].Value), Type: jsonString(r.Fields["type"].Value)}
		_ = json.Unmarshal(r.Fields["size"].Value, &f.Size) // left out, it is 0
		out = append(out, f)
	}
	return out, rows.Err()
}

func (v *V1) NoteAITask(ctx context.Context, workspaceID string, link v1.AILink, task string) error {
	tx, ws, _, err := v.begin(ctx, workspaceID)
	if err != nil {
		return err
	}
	defer tx.Rollback()
	if err := v.audit(ctx, tx, ws.ID, link.Member, v1.AuditAITask, task, map[string]any{"link": link.Name}, v.clock()); err != nil {
		return err
	}
	return tx.Commit()
}

func (v *V1) RowReview(ctx context.Context, workspaceID, layer, row string) (*v1.Review, error) {
	layers, err := v.reviewLayers(ctx, v.d.db, workspaceID)
	if err != nil || !slices.Contains(layers, layer) {
		return nil, err
	}
	r, err := scanReview(v.d.db.QueryRowContext(ctx, `SELECT `+reviewCols+` FROM v1_reviews r WHERE r.workspace_id = ? AND r.row_id = ?`, workspaceID, row))
	if errors.Is(err, sql.ErrNoRows) {
		return &v1.Review{ReviewRow: v1.ReviewRow{Layer: layer, Row: row}, State: v1.ReviewPending}, nil
	}
	return &r, err
}
