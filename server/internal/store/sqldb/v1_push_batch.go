package sqldb

import (
	"context"
	"database/sql"
	"encoding/json"
	"strings"

	v1 "github.com/GeoCrew-Dev/GeoCrew/server/internal/store/v1"
)

// What a push reads and writes, together rather than change by change: over a
// network each question to the database costs the way there and back, while
// everyone else's push to the workspace waits for its lock.

// batchRows is how many rows go into one statement: SQLite takes 32766
// values in one, PostgreSQL 65535.
const batchRows = 200

// before is what is stored of what a push touches.
type before struct {
	changes map[string]int64  // changes received earlier, with the seq each got
	rows    map[string]v1.Row // by id; asked says for which none is stored, too
	reviews map[string]string // the state of rows someone reviewed
	asked   map[string]bool
	// To be written: rows by id, in the order first changed, and the changes.
	dirty  []string
	record [][]any
}

// readBefore reads what changes are about: them, if they came before, their
// rows, and the rows attachments among them are on. It comes before the first
// of them ([push.one]), and write after the last.
func (p *push) readBefore(ctx context.Context, changes []v1.Change) error {
	p.old = before{changes: map[string]int64{}, rows: map[string]v1.Row{}, reviews: map[string]string{}, asked: map[string]bool{}}
	ids, rows := make([]any, 0, len(changes)), make([]any, 0, len(changes))
	want := func(id string) {
		if uuidPattern.MatchString(id) && !p.old.asked[id] {
			p.old.asked[id] = true
			rows = append(rows, id)
		}
	}
	for _, c := range changes {
		if uuidPattern.MatchString(c.ID) { // others are refused
			ids = append(ids, c.ID)
		}
		if c.Layer == v1.TableLayers {
			continue
		}
		want(c.Row)
		if c.Layer == v1.TableAttachments {
			want(jsonString(c.Set["target_row"].Value))
		}
	}
	if err := p.tx.QueryRowContext(ctx, `SELECT last_seq FROM v1_workspaces WHERE id = ?`, p.ws.ID).Scan(&p.last); err != nil {
		return err
	}
	err := p.byIDs(ctx, `SELECT id, seq FROM v1_changes WHERE workspace_id = ? AND id IN `, ids, func(r *sql.Rows) error {
		var id string
		var seq int64
		err := r.Scan(&id, &seq)
		p.old.changes[id] = seq
		return err
	})
	if err != nil {
		return err
	}
	return p.readRows(ctx, rows)
}

func (p *push) readRows(ctx context.Context, ids []any) error {
	err := p.byIDs(ctx, `SELECT `+rowCols+` FROM v1_rows WHERE workspace_id = ? AND id IN `, ids, func(r *sql.Rows) error {
		row, err := scanRow(r)
		p.old.rows[row.ID] = row
		return err
	})
	if err != nil {
		return err
	}
	return p.byIDs(ctx, `SELECT row_id, state FROM v1_reviews WHERE workspace_id = ? AND row_id IN `, ids, func(r *sql.Rows) error {
		var id, state string
		err := r.Scan(&id, &state)
		p.old.reviews[id] = state
		return err
	})
}

// byIDs asks query, which ends in "IN", for ids, a batch at a time.
func (p *push) byIDs(ctx context.Context, query string, ids []any, each func(*sql.Rows) error) error {
	for len(ids) > 0 {
		n := min(len(ids), batchRows)
		rows, err := p.tx.QueryContext(ctx, query+tuple(n), append([]any{p.ws.ID}, ids[:n]...)...)
		if err != nil {
			return err
		}
		for rows.Next() {
			if err := each(rows); err != nil {
				rows.Close()
				return err
			}
		}
		rows.Close()
		if err := rows.Err(); err != nil {
			return err
		}
		ids = ids[n:]
	}
	return nil
}

func tuple(n int) string { return "(?" + strings.Repeat(",?", n-1) + ")" }

// row is row id as stored, with what this push did to it.
func (p *push) row(ctx context.Context, id string) (v1.Row, bool, error) {
	if !p.old.asked[id] && uuidPattern.MatchString(id) { // the row an attachment stored earlier is on
		p.old.asked[id] = true
		if err := p.readRows(ctx, []any{id}); err != nil {
			return v1.Row{}, false, err
		}
	}
	r, ok := p.old.rows[id]
	return r, ok, nil
}

// put keeps a row to be written at the end of the push.
func (p *push) put(r v1.Row) {
	p.old.rows[r.ID] = r
	p.old.dirty = append(p.old.dirty, r.ID)
}

// next is the workspace's next sequence number, which rows and layers share;
// the workspace is locked, so nobody else takes it. write stores the last one.
func (p *push) next() int64 {
	p.last++
	return p.last
}

// write stores the rows, the changes and the last sequence number.
func (p *push) write(ctx context.Context) error {
	rows := make([][]any, 0, len(p.old.dirty))
	for _, id := range p.old.dirty { // each once: a push has one change per row
		r := p.old.rows[id]
		fields, err := json.Marshal(r.Fields)
		if err != nil {
			return err
		}
		deleted := ""
		if r.Deleted != nil {
			b, err := json.Marshal(r.Deleted)
			if err != nil {
				return err
			}
			deleted = string(b)
		}
		rows = append(rows, []any{p.ws.ID, r.Layer, r.ID, r.Owner, string(fields), deleted, b2i(r.Conflicted), r.Seq, fmtV1Time(r.MadeAt)})
	}
	if err := p.insert(ctx, `INSERT INTO v1_rows (workspace_id, `+rowCols+`) VALUES `, rows,
		` ON CONFLICT (workspace_id, id) DO UPDATE SET fields = excluded.fields, deleted = excluded.deleted, conflicted = excluded.conflicted, seq = excluded.seq`); err != nil {
		return err
	}
	if err := p.insert(ctx, `INSERT INTO v1_changes (workspace_id, id, row_id, seq, by_member, at, body) VALUES `, p.old.record, ""); err != nil {
		return err
	}
	_, err := p.tx.ExecContext(ctx, `UPDATE v1_workspaces SET last_seq = ? WHERE id = ?`, p.last, p.ws.ID)
	return err
}

func (p *push) insert(ctx context.Context, query string, rows [][]any, end string) error {
	for len(rows) > 0 {
		n := min(len(rows), batchRows)
		var q strings.Builder
		q.WriteString(query)
		args := make([]any, 0, n*len(rows[0]))
		for i, r := range rows[:n] {
			if i > 0 {
				q.WriteByte(',')
			}
			q.WriteString(tuple(len(r)))
			args = append(args, r...)
		}
		q.WriteString(end)
		if _, err := p.tx.ExecContext(ctx, q.String(), args...); err != nil {
			return err
		}
		rows = rows[n:]
	}
	return nil
}

// unreview makes row pending again if it was passed or returned: it, or an
// attachment on it, has changed (protocol 15.1). What was said of it stays.
func (p *push) unreview(ctx context.Context, row string) error {
	if _, _, err := p.row(ctx, row); err != nil {
		return err
	}
	if state, ok := p.old.reviews[row]; !ok || state == v1.ReviewPending {
		return nil
	}
	p.old.reviews[row] = v1.ReviewPending
	seq, err := nextReviewSeq(ctx, p.tx, p.ws.ID)
	if err != nil {
		return err
	}
	_, err = p.tx.ExecContext(ctx, `UPDATE v1_reviews SET state = ?, seq = ? WHERE workspace_id = ? AND row_id = ?`, v1.ReviewPending, seq, p.ws.ID, row)
	return err
}
