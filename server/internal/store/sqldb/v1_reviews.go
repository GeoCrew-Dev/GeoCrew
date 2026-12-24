package sqldb

import (
	"context"
	"database/sql"
	"encoding/json"
	"errors"
	"sort"
	"strings"
	"unicode/utf8"

	"github.com/GeoCrew-Dev/GeoCrew/server/internal/merge"
	"github.com/GeoCrew-Dev/GeoCrew/server/internal/perm"
	"github.com/GeoCrew-Dev/GeoCrew/server/internal/store"
	v1 "github.com/GeoCrew-Dev/GeoCrew/server/internal/store/v1"
)

// Reviews (protocol v1 section 15).

const reviewCols = `r.row_id, r.layer_id, r.seq, r.state, r.verdict`

func scanReview(r rowScanner, more ...any) (v1.Review, error) {
	var out v1.Review
	var verdict string
	if err := r.Scan(append([]any{&out.Row, &out.Layer, &out.Seq, &out.State, &verdict}, more...)...); err != nil {
		return out, err
	}
	if verdict != "" {
		out.Verdict = &v1.Verdict{}
		if err := json.Unmarshal([]byte(verdict), out.Verdict); err != nil {
			return out, err
		}
		out.Verdict.At = out.Verdict.At.UTC()
	}
	return out, nil
}

func nextReviewSeq(ctx context.Context, q querier, workspaceID string) (int64, error) {
	var seq int64
	err := q.QueryRowContext(ctx, `UPDATE v1_workspaces SET last_review_seq = last_review_seq + 1 WHERE id = ? RETURNING last_review_seq`, workspaceID).Scan(&seq)
	return seq, err
}

func (v *V1) ReviewSeq(ctx context.Context, workspaceID string) (int64, error) {
	var seq int64
	err := v.d.db.QueryRowContext(ctx, `SELECT last_review_seq FROM v1_workspaces WHERE id = ?`, workspaceID).Scan(&seq)
	if errors.Is(err, sql.ErrNoRows) {
		return 0, store.ErrNotFound
	}
	return seq, err
}

// reviewLayers is the layers under review that are still there, in order.
func (v *V1) reviewLayers(ctx context.Context, q querier, workspaceID string) ([]string, error) {
	on, err := strings2(ctx, q, `SELECT layer_id FROM v1_review_layers WHERE workspace_id = ?`, workspaceID)
	if err != nil || len(on) == 0 {
		return []string{}, err
	}
	layers, err := v.layerMap(ctx, q, workspaceID)
	if err != nil {
		return nil, err
	}
	out := []string{}
	for _, id := range on {
		if l, ok := layers[id]; ok && !isDeleted(l) {
			out = append(out, id)
		}
	}
	sort.Strings(out)
	return out, nil
}

func (v *V1) SetReviewLayer(ctx context.Context, workspaceID, actor, layer string, on bool) ([]string, error) {
	tx, ws, _, err := v.begin(ctx, workspaceID)
	if err != nil {
		return nil, err
	}
	defer tx.Rollback()
	switch {
	case actor != ws.Leader:
		return nil, store.ErrForbidden
	case ws.ArchivedAt != nil:
		return nil, store.ErrArchived
	}
	layers, err := v.layerMap(ctx, tx, ws.ID)
	if err != nil {
		return nil, err
	}
	if l, ok := layers[layer]; !ok || isDeleted(l) {
		return nil, store.ErrNotFound
	}
	query := `DELETE FROM v1_review_layers WHERE workspace_id = ? AND layer_id = ?`
	if on {
		query = `INSERT INTO v1_review_layers (workspace_id, layer_id) VALUES (?,?) ON CONFLICT DO NOTHING`
	}
	res, err := tx.ExecContext(ctx, query, ws.ID, layer)
	if err != nil {
		return nil, err
	}
	if n, err := res.RowsAffected(); err != nil {
		return nil, err
	} else if n > 0 {
		if _, err := nextReviewSeq(ctx, tx, ws.ID); err != nil {
			return nil, err
		}
	}
	out, err := v.reviewLayers(ctx, tx, ws.ID)
	if err != nil {
		return nil, err
	}
	return out, tx.Commit()
}

func (v *V1) Review(ctx context.Context, workspaceID, actor string, in v1.ReviewInput) ([]v1.Review, []v1.ReviewRefusal, error) {
	note := strings.TrimSpace(in.Note)
	switch {
	case in.State != v1.ReviewPassed && in.State != v1.ReviewReturned && in.State != v1.ReviewPending,
		in.State == v1.ReviewReturned && note == "",
		in.State == v1.ReviewPending && note != "",
		utf8.RuneCountInString(note) > v1.MaxReviewNote,
		len(in.Rows) == 0 || len(in.Rows) > v1.MaxReviewRows:
		return nil, nil, store.ErrInvalid
	}
	seen := map[string]bool{}
	for _, r := range in.Rows {
		if seen[r.Row] {
			return nil, nil, store.ErrInvalid
		}
		seen[r.Row] = true
	}
	tx, ws, acc, err := v.begin(ctx, workspaceID)
	if err != nil {
		return nil, nil, err
	}
	defer tx.Rollback()
	switch {
	case !isMember(acc, actor) || !acc.Has(actor, perm.Review):
		return nil, nil, store.ErrForbidden
	case ws.ArchivedAt != nil:
		return nil, nil, store.ErrArchived
	}
	layers, err := v.reviewLayers(ctx, tx, ws.ID)
	if err != nil {
		return nil, nil, err
	}
	on := map[string]bool{}
	for _, l := range layers {
		on[l] = true
	}
	photos, err := v.attachedSince(ctx, tx, ws.ID, in.BaseSeq)
	if err != nil {
		return nil, nil, err
	}
	done, refused := []v1.Review{}, []v1.ReviewRefusal{}
	for _, r := range in.Rows {
		row, err := scanRow(tx.QueryRowContext(ctx, `SELECT `+rowCols+` FROM v1_rows WHERE workspace_id = ? AND id = ?`, ws.ID, r.Row))
		if err != nil && !errors.Is(err, store.ErrNotFound) {
			return nil, nil, err
		}
		why := ""
		switch {
		case err != nil || row.Layer != r.Layer || rowGone(row) || !acc.CanSeeRow(actor, row.Layer, row.Owner):
			why = v1.ReviewUnknownRow
		case !on[r.Layer]:
			why = v1.ReviewNotReviewed
		case row.Seq > in.BaseSeq || photos[r.Row]:
			why = v1.ReviewChanged
		}
		if why != "" {
			refused = append(refused, v1.ReviewRefusal{ReviewRow: r, Error: why})
			continue
		}
		review, err := v.mark(ctx, tx, ws.ID, actor, r, in.State, note)
		if err != nil {
			return nil, nil, err
		}
		review.Owner = row.Owner
		done = append(done, review)
	}
	return done, refused, tx.Commit()
}

// mark writes what actor says of row r, unless that stands already.
func (v *V1) mark(ctx context.Context, tx *Tx, workspaceID, actor string, r v1.ReviewRow, state, note string) (v1.Review, error) {
	was, err := scanReview(tx.QueryRowContext(ctx, `SELECT `+reviewCols+` FROM v1_reviews r WHERE r.workspace_id = ? AND r.row_id = ?`, workspaceID, r.Row))
	switch {
	case errors.Is(err, sql.ErrNoRows):
		was = v1.Review{ReviewRow: r, State: v1.ReviewPending}
	case err != nil:
		return was, err
	}
	if was.State == state && (state == v1.ReviewPending && was.Verdict == nil || was.Verdict != nil && state != v1.ReviewPending && was.Verdict.Note == note) {
		return was, nil
	}
	now := v1.Review{ReviewRow: r, State: state}
	verdict := ""
	if state != v1.ReviewPending {
		now.Verdict = &v1.Verdict{State: state, Note: note, By: actor, At: v.clock().UTC()}
		b, err := json.Marshal(now.Verdict)
		if err != nil {
			return now, err
		}
		verdict = string(b)
	}
	if now.Seq, err = nextReviewSeq(ctx, tx, workspaceID); err != nil {
		return now, err
	}
	_, err = tx.ExecContext(ctx, `INSERT INTO v1_reviews (workspace_id, row_id, layer_id, seq, state, verdict) VALUES (?,?,?,?,?,?)
		ON CONFLICT (workspace_id, row_id) DO UPDATE SET seq = excluded.seq, state = excluded.state, verdict = excluded.verdict`,
		workspaceID, r.Row, r.Layer, now.Seq, state, verdict)
	return now, err
}

func rowGone(row v1.Row) bool { return row.Deleted != nil && string(row.Deleted.Value) == "true" }

// attachedSince is the rows whose attachments changed after seq since: the
// few latest, so they are read rather than looked for row by row.
func (v *V1) attachedSince(ctx context.Context, q querier, workspaceID string, since int64) (map[string]bool, error) {
	rows, err := q.QueryContext(ctx, `SELECT fields FROM v1_rows WHERE workspace_id = ? AND seq > ? AND layer_id = ?`, workspaceID, since, v1.TableAttachments)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	out := map[string]bool{}
	for rows.Next() {
		var raw string
		if err := rows.Scan(&raw); err != nil {
			return nil, err
		}
		var fields map[string]merge.Field
		if err := json.Unmarshal([]byte(raw), &fields); err != nil {
			return nil, err
		}
		out[jsonString(fields["target_row"].Value)] = true
	}
	return out, rows.Err()
}

// unreview makes row pending again if it was passed or returned: it, or an
// attachment on it, has changed (protocol 15.1). What was said of it stays.
func (p *push) unreview(ctx context.Context, row string) error {
	var state string
	err := p.tx.QueryRowContext(ctx, `SELECT state FROM v1_reviews WHERE workspace_id = ? AND row_id = ?`, p.ws.ID, row).Scan(&state)
	if errors.Is(err, sql.ErrNoRows) || err == nil && state == v1.ReviewPending {
		return nil
	}
	if err != nil {
		return err
	}
	seq, err := nextReviewSeq(ctx, p.tx, p.ws.ID)
	if err != nil {
		return err
	}
	_, err = p.tx.ExecContext(ctx, `UPDATE v1_reviews SET state = ?, seq = ? WHERE workspace_id = ? AND row_id = ?`, v1.ReviewPending, seq, p.ws.ID, row)
	return err
}

func (v *V1) Reviews(ctx context.Context, workspaceID, actor string, after int64, limit int) (v1.ReviewPage, error) {
	if limit <= 0 {
		limit = v1.DefaultReviewsPage
	}
	limit = min(limit, v1.MaxReviewsPage)
	page := v1.ReviewPage{Layers: []string{}, Reviews: []v1.Review{}, Seq: after}
	tx, _, acc, err := v.begin(ctx, workspaceID)
	if err != nil {
		return page, err
	}
	defer tx.Rollback()
	if !isMember(acc, actor) {
		return page, store.ErrForbidden
	}
	layers, err := v.reviewLayers(ctx, tx, workspaceID)
	if err != nil {
		return page, err
	}
	for _, l := range layers {
		if acc.Level(actor, perm.ViewLayer, l) > perm.None {
			page.Layers = append(page.Layers, l)
		}
	}
	rows, err := tx.QueryContext(ctx, `SELECT `+reviewCols+`, w.owner FROM v1_reviews r JOIN v1_rows w ON w.workspace_id = r.workspace_id AND w.id = r.row_id
		WHERE r.workspace_id = ? AND r.seq > ? ORDER BY r.seq LIMIT ?`, workspaceID, after, limit+1)
	if err != nil {
		return page, err
	}
	defer rows.Close()
	for n := 0; rows.Next(); n++ {
		var owner string
		r, err := scanReview(rows, &owner)
		r.Owner = owner
		if err != nil {
			return page, err
		}
		if n == limit {
			page.More = true
			break
		}
		page.Seq = r.Seq
		if acc.CanSeeRow(actor, r.Layer, owner) {
			page.Reviews = append(page.Reviews, r)
		}
	}
	return page, rows.Err()
}
