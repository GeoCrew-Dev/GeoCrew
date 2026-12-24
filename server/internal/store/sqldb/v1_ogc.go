package sqldb

import (
	"context"
	"crypto/rand"
	"database/sql"
	"errors"
	"sort"
	"time"

	"github.com/GeoCrew-Dev/GeoCrew/server/internal/perm"
	"github.com/GeoCrew-Dev/GeoCrew/server/internal/store"
	v1 "github.com/GeoCrew-Dev/GeoCrew/server/internal/store/v1"
)

// Tokens for desktop GIS and the rows they read (protocol v1 section 17).

// newOGCToken draws 20 characters from the invite alphabet (100 bits): it
// may be typed from a phone's screen into a computer.
func newOGCToken() string {
	b := make([]byte, 20)
	if _, err := rand.Read(b); err != nil {
		panic(err)
	}
	for i := range b {
		b[i] = inviteAlphabet[int(b[i])%len(inviteAlphabet)]
	}
	return string(b)
}

func (v *V1) CreateOGCToken(ctx context.Context, workspaceID, actor, name string) (v1.OGCToken, string, error) {
	name, err := clean(name, 64)
	if err != nil {
		return v1.OGCToken{}, "", err
	}
	tx, ws, acc, err := v.begin(ctx, workspaceID)
	if err != nil {
		return v1.OGCToken{}, "", err
	}
	defer tx.Rollback()
	if !isMember(acc, actor) || !acc.Has(actor, perm.ExportData) {
		return v1.OGCToken{}, "", store.ErrForbidden
	}
	if ws.ArchivedAt != nil {
		return v1.OGCToken{}, "", store.ErrArchived
	}
	var n int
	if err := tx.QueryRowContext(ctx, `SELECT COUNT(*) FROM v1_ogc_tokens WHERE workspace_id = ? AND member_id = ? AND revoked_at = ''`, ws.ID, actor).Scan(&n); err != nil {
		return v1.OGCToken{}, "", err
	}
	if n >= v1.MaxOGCTokens {
		return v1.OGCToken{}, "", v1.ErrTooMany
	}
	token := newOGCToken()
	out := v1.OGCToken{ID: newUUID(), Name: name, Member: actor, CreatedAt: parseTime(fmtV1Time(v.clock()))}
	if _, err := tx.ExecContext(ctx, `INSERT INTO v1_ogc_tokens (workspace_id, id, member_id, name, token_hash, created_at) VALUES (?,?,?,?,?,?)`,
		ws.ID, out.ID, actor, name, hashToken(token), fmtV1Time(out.CreatedAt)); err != nil {
		return v1.OGCToken{}, "", err
	}
	if err := v.audit(ctx, tx, ws.ID, actor, v1.AuditCreateOGCToken, out.ID, map[string]any{"name": name, "member": actor}, out.CreatedAt); err != nil {
		return v1.OGCToken{}, "", err
	}
	return out, token, tx.Commit()
}

func (v *V1) OGCTokens(ctx context.Context, workspaceID, actor string) ([]v1.OGCToken, error) {
	acc, err := v.Access(ctx, workspaceID)
	if err != nil {
		return nil, err
	}
	if !isMember(acc, actor) {
		return nil, store.ErrForbidden
	}
	query, args := `SELECT id, name, member_id, created_at, last_used_at FROM v1_ogc_tokens WHERE workspace_id = ? AND revoked_at = ''`, []any{workspaceID}
	if actor != acc.Leader {
		query, args = query+` AND member_id = ?`, append(args, actor)
	}
	rows, err := v.d.db.QueryContext(ctx, query+` ORDER BY created_at, id`, args...)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	out := []v1.OGCToken{}
	for rows.Next() {
		var t v1.OGCToken
		var created, used string
		if err := rows.Scan(&t.ID, &t.Name, &t.Member, &created, &used); err != nil {
			return nil, err
		}
		t.CreatedAt = parseTime(created)
		if used != "" {
			at := parseTime(used)
			t.LastUsedAt = &at
		}
		out = append(out, t)
	}
	return out, rows.Err()
}

func (v *V1) RevokeOGCToken(ctx context.Context, workspaceID, actor, id string) error {
	tx, ws, acc, err := v.begin(ctx, workspaceID)
	if err != nil {
		return err
	}
	defer tx.Rollback()
	if !isMember(acc, actor) {
		return store.ErrForbidden
	}
	var owner, name string
	err = tx.QueryRowContext(ctx, `SELECT member_id, name FROM v1_ogc_tokens WHERE workspace_id = ? AND id = ? AND revoked_at = ''`, ws.ID, id).Scan(&owner, &name)
	if errors.Is(err, sql.ErrNoRows) || err == nil && owner != actor && actor != ws.Leader {
		return store.ErrNotFound
	}
	if err != nil {
		return err
	}
	at := v.clock()
	if _, err := tx.ExecContext(ctx, `UPDATE v1_ogc_tokens SET revoked_at = ? WHERE id = ?`, fmtV1Time(at), id); err != nil {
		return err
	}
	if err := v.audit(ctx, tx, ws.ID, actor, v1.AuditRevokeOGCToken, id, map[string]any{"name": name, "member": owner}, at); err != nil {
		return err
	}
	return tx.Commit()
}

func (v *V1) AuthenticateOGC(ctx context.Context, token string) (v1.Workspace, v1.Member, error) {
	token = normalizeCode(token)
	if token == "" {
		return v1.Workspace{}, v1.Member{}, store.ErrUnauthorized
	}
	var id, wsID, memberID, used string
	err := v.d.db.QueryRowContext(ctx, `SELECT t.id, t.workspace_id, t.member_id, t.last_used_at FROM v1_ogc_tokens t JOIN v1_members m ON m.id = t.member_id
		WHERE t.token_hash = ? AND t.revoked_at = '' AND m.removed_at = ''`, hashToken(token)).Scan(&id, &wsID, &memberID, &used)
	if errors.Is(err, sql.ErrNoRows) {
		return v1.Workspace{}, v1.Member{}, store.ErrUnauthorized
	}
	if err != nil {
		return v1.Workspace{}, v1.Member{}, err
	}
	ws, err := v.Workspace(ctx, wsID)
	if err != nil {
		return v1.Workspace{}, v1.Member{}, err
	}
	m, err := v.member(ctx, v.d.db, wsID, memberID)
	if err != nil {
		return v1.Workspace{}, v1.Member{}, err
	}
	if now := fmtV1Time(v.clock().Truncate(time.Minute)); now > used {
		if _, err := v.d.db.ExecContext(ctx, `UPDATE v1_ogc_tokens SET last_used_at = ? WHERE id = ?`, now, id); err != nil {
			return v1.Workspace{}, v1.Member{}, err
		}
	}
	return ws, m, nil
}

func (v *V1) OGCLayers(ctx context.Context, workspaceID, member string) ([]v1.OGCLayer, error) {
	acc, err := v.Access(ctx, workspaceID)
	if err != nil {
		return nil, err
	}
	if !isMember(acc, member) || !acc.Has(member, perm.ExportData) {
		return nil, store.ErrForbidden
	}
	layers, err := v.layerMap(ctx, v.d.db, workspaceID)
	if err != nil {
		return nil, err
	}
	out := []v1.OGCLayer{}
	for id, l := range layers {
		// What the phone may keep for good is what may be taken out (4.9).
		keep := acc.Level(member, perm.KeepRows, id)
		if isDeleted(l) || acc.Level(member, perm.ViewLayer, id) == perm.None || keep == perm.None {
			continue
		}
		o := v1.OGCLayer{Layer: l}
		if keep != perm.All || acc.Level(member, perm.ViewRows, id) != perm.All {
			o.Owner = member
		}
		out = append(out, o)
	}
	sort.Slice(out, func(i, j int) bool { return out[i].ID < out[j].ID })
	return out, nil
}

// ogcWhere chooses the rows of l that are there.
func ogcWhere(workspaceID string, l v1.OGCLayer) (string, []any) {
	where, args := ` WHERE workspace_id = ? AND layer_id = ? AND (deleted = '' OR deleted LIKE ?)`, []any{workspaceID, l.ID, `%"value":false%`}
	if l.Owner != "" {
		where, args = where+` AND owner = ?`, append(args, l.Owner)
	}
	if l.Since > 0 {
		where, args = where+` AND seq > ?`, append(args, l.Since)
	}
	return where, args
}

func (v *V1) OGCRows(ctx context.Context, workspaceID string, l v1.OGCLayer, after string, batch int, each func(v1.Row) (bool, error)) error {
	where, args := ogcWhere(workspaceID, l)
	query := `SELECT ` + rowCols + ` FROM v1_rows` + where + ` AND id > ? ORDER BY id LIMIT ?`
	for {
		n, more := 0, true
		err := func() error {
			rows, err := v.d.db.QueryContext(ctx, query, append(args[:len(args):len(args)], after, batch)...)
			if err != nil {
				return err
			}
			defer rows.Close()
			for more && rows.Next() {
				r, err := scanRow(rows)
				if err != nil {
					return err
				}
				n, after = n+1, r.ID
				r.Fields = liveFields(l.Layer, r.Fields)
				if more, err = each(r); err != nil {
					return err
				}
			}
			return rows.Err()
		}()
		if err != nil || !more || n < batch {
			return err
		}
	}
}

func (v *V1) OGCRow(ctx context.Context, workspaceID string, l v1.OGCLayer, id string) (v1.Row, error) {
	where, args := ogcWhere(workspaceID, l)
	r, err := scanRow(v.d.db.QueryRowContext(ctx, `SELECT `+rowCols+` FROM v1_rows`+where+` AND id = ?`, append(args, id)...))
	if err != nil {
		return v1.Row{}, err
	}
	r.Fields = liveFields(l.Layer, r.Fields)
	return r, nil
}

func (v *V1) OGCCount(ctx context.Context, workspaceID string, l v1.OGCLayer) (int, error) {
	where, args := ogcWhere(workspaceID, l)
	var n int
	err := v.d.db.QueryRowContext(ctx, `SELECT COUNT(*) FROM v1_rows`+where, args...).Scan(&n)
	return n, err
}

func (v *V1) OGCSeq(ctx context.Context, workspaceID string, l v1.OGCLayer) (int64, error) {
	var seq int64
	err := v.d.db.QueryRowContext(ctx, `SELECT COALESCE(MAX(seq), 0) FROM v1_rows WHERE workspace_id = ? AND layer_id = ?`, workspaceID, l.ID).Scan(&seq)
	return seq, err
}
