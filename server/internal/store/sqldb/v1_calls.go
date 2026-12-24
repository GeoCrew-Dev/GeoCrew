package sqldb

import (
	"context"
	"database/sql"
	"encoding/json"
	"errors"
	"sort"
	"strings"
	"time"
	"unicode/utf8"

	"github.com/GeoCrew-Dev/GeoCrew/server/internal/perm"
	"github.com/GeoCrew-Dev/GeoCrew/server/internal/store"
	v1 "github.com/GeoCrew-Dev/GeoCrew/server/internal/store/v1"
)

// Calls for help, roll calls and outings (protocol v1 section 11.6).

// What a call stores besides its columns.
type callBody struct {
	At    time.Time `json:"at"`
	Place *v1.Place `json:"place,omitempty"`
}

// What an answer stores besides its columns.
type answerBody struct {
	Text  string    `json:"text,omitempty"`
	Place *v1.Place `json:"place,omitempty"`
}

// call reads the call message m carries, with its answers.
func (v *V1) call(ctx context.Context, q querier, workspaceID string, m *v1.Message) (*v1.Call, error) {
	var c v1.Call
	var due, late, ended, body string
	err := q.QueryRowContext(ctx, `SELECT kind, due, late_at, ended_at, ended_by, body FROM v1_calls WHERE workspace_id = ? AND message_id = ?`, workspaceID, m.ID).
		Scan(&c.Kind, &due, &late, &ended, &c.EndedBy, &body)
	if err != nil {
		return nil, err
	}
	var b callBody
	if err := json.Unmarshal([]byte(body), &b); err != nil {
		return nil, err
	}
	c.Due, c.LateAt, c.EndedAt, c.At, c.Place = optTime(due), optTime(late), optTime(ended), b.At, b.Place
	if c.Answers, err = v.answers(ctx, q, workspaceID, m.ID); err != nil {
		return nil, err
	}
	if c.Kind == v1.CallRoll {
		err = v.setWaiting(ctx, q, workspaceID, m, &c)
	}
	return &c, err
}

func (v *V1) answers(ctx context.Context, q querier, workspaceID, id string) ([]v1.CallAnswer, error) {
	rows, err := q.QueryContext(ctx, `SELECT member_id, state, at, body FROM v1_call_answers WHERE workspace_id = ? AND message_id = ? ORDER BY at, member_id`, workspaceID, id)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	out := []v1.CallAnswer{}
	for rows.Next() {
		var a v1.CallAnswer
		var at, body string
		if err := rows.Scan(&a.Member, &a.State, &at, &body); err != nil {
			return nil, err
		}
		var b answerBody
		if err := json.Unmarshal([]byte(body), &b); err != nil {
			return nil, err
		}
		a.At, a.Text, a.Place = parseTime(at), b.Text, b.Place
		out = append(out, a)
	}
	return out, rows.Err()
}

// setWaiting fills in whom roll call c still waits for: the members of then
// who are still here, without its maker and those who answered.
func (v *V1) setWaiting(ctx context.Context, q querier, workspaceID string, m *v1.Message, c *v1.Call) error {
	ids, err := strings2(ctx, q, `SELECT id FROM v1_members WHERE workspace_id = ? AND removed_at = '' AND joined_at <= ? AND id <> ? ORDER BY joined_at, id`,
		workspaceID, fmtV1Time(m.At), m.Author)
	if err != nil {
		return err
	}
	answered := map[string]bool{}
	for _, a := range c.Answers {
		answered[a.Member] = true
	}
	c.Waiting = []string{}
	for _, id := range ids {
		if !answered[id] {
			c.Waiting = append(c.Waiting, id)
		}
	}
	return nil
}

// callFor is the call of m as reader sees it: where those answering a roll
// call are is for its maker, the leader and those who see positions.
func callFor(acc perm.Workspace, reader string, m v1.Message) *v1.Call {
	if m.Call == nil || m.Call.Kind != v1.CallRoll || reader == m.Author || reader == acc.Leader || acc.Has(reader, perm.ViewLocations) {
		return m.Call
	}
	c := *m.Call
	c.Answers = append([]v1.CallAnswer{}, c.Answers...)
	for i := range c.Answers {
		if c.Answers[i].Member != reader {
			c.Answers[i].Place = nil
		}
	}
	return &c
}

// cleanCallPlace checks a place and moves its time to the server's clock.
func cleanCallPlace(p *v1.Place, phoneNow, now time.Time) (*v1.Place, error) {
	if p == nil {
		return nil, nil
	}
	if p.Lon < -180 || p.Lon > 180 || p.Lat < -90 || p.Lat > 90 || p.Accuracy != nil && *p.Accuracy < 0 {
		return nil, store.ErrInvalid
	}
	out := *p
	if p.At != nil {
		at := v1.PhoneTime{At: *p.At, Now: phoneNow}.Server(now)
		out.At = &at
	}
	return &out, nil
}

// placeRef is a call's place as any message's, for clients that know no calls.
func placeRef(p *v1.Place) *v1.MessageRef {
	if p == nil {
		return nil
	}
	lon, lat := p.Lon, p.Lat
	return &v1.MessageRef{Kind: "place", Lon: &lon, Lat: &lat}
}

func (v *V1) StartCall(ctx context.Context, workspaceID, actor string, in v1.CallInput) (v1.Message, bool, error) {
	text := strings.TrimSpace(in.Text)
	timed := in.Kind == v1.CallRoll || in.Kind == v1.CallOuting
	if !fieldPattern.MatchString(in.ID) || !timed && in.Kind != v1.CallHelp || timed != (in.Due != nil) || utf8.RuneCountInString(text) > v1.MaxMessageText {
		return v1.Message{}, false, store.ErrInvalid
	}
	tx, ws, acc, err := v.begin(ctx, workspaceID)
	if err != nil {
		return v1.Message{}, false, err
	}
	defer tx.Rollback()
	if !isMember(acc, actor) {
		return v1.Message{}, false, store.ErrForbidden
	}
	if old, err := scanMessage(tx.QueryRowContext(ctx, `SELECT `+messageCols+` FROM v1_messages WHERE workspace_id = ? AND id = ?`, ws.ID, in.ID)); err == nil {
		if old.Author != actor || old.Call == nil && !old.Deleted {
			return v1.Message{}, false, store.ErrConflict
		}
		err := v.addTo(ctx, tx, ws.ID, &old)
		return old, false, err
	} else if !errors.Is(err, store.ErrNotFound) {
		return v1.Message{}, false, err
	}
	if in.Kind == v1.CallRoll && !acc.Has(actor, perm.StartRollcall) {
		return v1.Message{}, false, store.ErrForbidden
	}
	if ws.ArchivedAt != nil {
		return v1.Message{}, false, store.ErrArchived
	}
	now := v.clock()
	place, err := cleanCallPlace(in.Place, in.When.Now, now)
	if err != nil {
		return v1.Message{}, false, err
	}
	c := &v1.Call{Kind: in.Kind, At: in.When.Server(now), Place: place}
	if timed {
		due := in.Due.UTC().Truncate(time.Second)
		if d := due.Sub(now); d > v1.MaxCallDue || d < -v1.MaxCallDue {
			return v1.Message{}, false, store.ErrInvalid
		}
		c.Due = &due
	}
	if err := v.ensureLobby(ctx, tx, ws.ID); err != nil {
		return v1.Message{}, false, err
	}
	m := v1.Message{ID: in.ID, Channel: v1.Lobby, Author: actor, At: now, Text: text, Ref: placeRef(place), Call: c}
	if err := tx.QueryRowContext(ctx, `UPDATE v1_workspaces SET last_message_seq = last_message_seq + 1 WHERE id = ? RETURNING last_message_seq`, ws.ID).Scan(&m.Seq); err != nil {
		return v1.Message{}, false, err
	}
	body, err := json.Marshal(messageBody{Text: m.Text, Ref: m.Ref, Call: true})
	if err != nil {
		return v1.Message{}, false, err
	}
	if _, err := tx.ExecContext(ctx, `INSERT INTO v1_messages (workspace_id, id, channel_id, seq, author, at, body, edited_at, deleted) VALUES (?,?,?,?,?,?,?,'',0)`,
		ws.ID, m.ID, m.Channel, m.Seq, m.Author, fmtV1Time(m.At), string(body)); err != nil {
		return v1.Message{}, false, err
	}
	if body, err = json.Marshal(callBody{At: c.At, Place: c.Place}); err != nil {
		return v1.Message{}, false, err
	}
	if _, err := tx.ExecContext(ctx, `INSERT INTO v1_calls (workspace_id, message_id, kind, due, body) VALUES (?,?,?,?,?)`,
		ws.ID, m.ID, c.Kind, fmtOptTime(c.Due), string(body)); err != nil {
		return v1.Message{}, false, err
	}
	if err := v.addTo(ctx, tx, ws.ID, &m); err != nil {
		return v1.Message{}, false, err
	}
	return m, true, tx.Commit()
}

// openCall starts a change of call id by actor, a member.
func (v *V1) openCall(ctx context.Context, workspaceID, actor, id string) (*Tx, perm.Workspace, v1.Message, error) {
	tx, ws, acc, err := v.begin(ctx, workspaceID)
	if err != nil {
		return nil, acc, v1.Message{}, err
	}
	m, err := v.callMessage(ctx, tx, ws.ID, id)
	switch {
	case err != nil:
	case !isMember(acc, actor):
		err = store.ErrForbidden
	case ws.ArchivedAt != nil:
		err = store.ErrArchived
	}
	if err != nil {
		tx.Rollback()
		return nil, acc, v1.Message{}, err
	}
	return tx, acc, m, nil
}

func (v *V1) callMessage(ctx context.Context, q querier, workspaceID, id string) (v1.Message, error) {
	m, err := scanMessage(q.QueryRowContext(ctx, `SELECT `+messageCols+` FROM v1_messages WHERE workspace_id = ? AND id = ?`, workspaceID, id))
	if err != nil {
		return m, err
	}
	if m.Call == nil {
		return m, store.ErrNotFound
	}
	err = v.addTo(ctx, q, workspaceID, &m)
	return m, err
}

func (v *V1) MoveCall(ctx context.Context, workspaceID, actor, id string, p v1.Place, phoneNow time.Time) (v1.Message, bool, error) {
	tx, _, m, err := v.openCall(ctx, workspaceID, actor, id)
	if err != nil {
		return v1.Message{}, false, err
	}
	defer tx.Rollback()
	c := m.Call
	if c.Kind != v1.CallHelp {
		return v1.Message{}, false, store.ErrInvalid
	}
	if m.Author != actor {
		return v1.Message{}, false, store.ErrForbidden
	}
	now := v.clock()
	place, err := cleanCallPlace(&p, phoneNow, now)
	if err != nil {
		return v1.Message{}, false, err
	}
	if place.At == nil {
		at := now.UTC()
		place.At = &at
	}
	if c.EndedAt != nil || c.Place != nil && c.Place.At != nil && place.At.Before(*c.Place.At) {
		return m, false, nil
	}
	c.Place, m.Ref = place, placeRef(place)
	body, err := json.Marshal(callBody{At: c.At, Place: c.Place})
	if err != nil {
		return v1.Message{}, false, err
	}
	if _, err := tx.ExecContext(ctx, `UPDATE v1_calls SET body = ? WHERE workspace_id = ? AND message_id = ?`, string(body), workspaceID, m.ID); err != nil {
		return v1.Message{}, false, err
	}
	if body, err = json.Marshal(messageBody{Text: m.Text, Ref: m.Ref, Call: true}); err != nil {
		return v1.Message{}, false, err
	}
	if _, err := tx.ExecContext(ctx, `UPDATE v1_messages SET body = ? WHERE workspace_id = ? AND id = ?`, string(body), workspaceID, m.ID); err != nil {
		return v1.Message{}, false, err
	}
	return m, true, tx.Commit()
}

func (v *V1) AnswerCall(ctx context.Context, workspaceID, actor, id string, in v1.AnswerInput) (v1.Message, bool, error) {
	text := strings.TrimSpace(in.Text)
	if utf8.RuneCountInString(text) > v1.MaxMessageText {
		return v1.Message{}, false, store.ErrInvalid
	}
	tx, _, m, err := v.openCall(ctx, workspaceID, actor, id)
	if err != nil {
		return v1.Message{}, false, err
	}
	defer tx.Rollback()
	c := m.Call
	switch c.Kind {
	case v1.CallHelp:
		if m.Author == actor || in.State != v1.AnswerSeen && in.State != v1.AnswerComing && in.State != v1.AnswerCannot {
			return v1.Message{}, false, store.ErrInvalid
		}
		if c.EndedAt != nil {
			return m, false, nil
		}
	case v1.CallRoll:
		if in.State != v1.AnswerHere {
			return v1.Message{}, false, store.ErrInvalid
		}
	default:
		return v1.Message{}, false, store.ErrInvalid
	}
	now := v.clock()
	place, err := cleanCallPlace(in.Place, in.When.Now, now)
	if err != nil {
		return v1.Message{}, false, err
	}
	a := v1.CallAnswer{Member: actor, State: in.State, At: in.When.Server(now), Text: text, Place: place}
	i := 0
	for i < len(c.Answers) && c.Answers[i].Member != actor {
		i++
	}
	if i < len(c.Answers) {
		old := c.Answers[i]
		if a.State == v1.AnswerSeen || old.State != v1.AnswerSeen && a.At.Before(old.At.Add(-reportSlack)) {
			return m, false, nil
		}
		if a.At.Before(old.At) {
			a.At = old.At
		}
		c.Answers[i] = a
	} else {
		c.Answers = append(c.Answers, a)
	}
	body, err := json.Marshal(answerBody{Text: a.Text, Place: a.Place})
	if err != nil {
		return v1.Message{}, false, err
	}
	if _, err := tx.ExecContext(ctx, `INSERT INTO v1_call_answers (workspace_id, message_id, member_id, state, at, body) VALUES (?,?,?,?,?,?)
		ON CONFLICT (workspace_id, message_id, member_id) DO UPDATE SET state = excluded.state, at = excluded.at, body = excluded.body`,
		workspaceID, m.ID, actor, a.State, fmtV1Time(a.At), string(body)); err != nil {
		return v1.Message{}, false, err
	}
	sort.SliceStable(c.Answers, func(i, j int) bool { return c.Answers[i].At.Before(c.Answers[j].At) })
	if c.Kind == v1.CallRoll {
		if err := v.setWaiting(ctx, tx, workspaceID, &m, c); err != nil {
			return v1.Message{}, false, err
		}
	}
	return m, true, tx.Commit()
}

func (v *V1) EndCall(ctx context.Context, workspaceID, actor, id string, when v1.PhoneTime) (v1.Message, bool, error) {
	tx, acc, m, err := v.openCall(ctx, workspaceID, actor, id)
	if err != nil {
		return v1.Message{}, false, err
	}
	defer tx.Rollback()
	if actor != m.Author && actor != acc.Leader {
		return v1.Message{}, false, store.ErrForbidden
	}
	if m.Call.EndedAt != nil {
		return m, false, nil
	}
	at := when.Server(v.clock())
	if at.Before(m.Call.At) {
		at = m.Call.At
	}
	m.Call.EndedAt, m.Call.EndedBy = &at, actor
	if _, err := tx.ExecContext(ctx, `UPDATE v1_calls SET ended_at = ?, ended_by = ? WHERE workspace_id = ? AND message_id = ?`, fmtV1Time(at), actor, workspaceID, m.ID); err != nil {
		return v1.Message{}, false, err
	}
	return m, true, tx.Commit()
}

func (v *V1) Call(ctx context.Context, workspaceID, actor, id string) (v1.Message, error) {
	acc, err := v.Access(ctx, workspaceID)
	if err != nil {
		return v1.Message{}, err
	}
	if !isMember(acc, actor) {
		return v1.Message{}, store.ErrForbidden
	}
	return v.callMessage(ctx, v.d.db, workspaceID, id)
}

func (v *V1) Calls(ctx context.Context, workspaceID, actor string) ([]v1.Message, error) {
	acc, err := v.Access(ctx, workspaceID)
	if err != nil {
		return nil, err
	}
	if !isMember(acc, actor) {
		return nil, store.ErrForbidden
	}
	ids, err := strings2(ctx, v.d.db, `SELECT c.message_id FROM v1_calls c JOIN v1_messages m ON m.workspace_id = c.workspace_id AND m.id = c.message_id
		WHERE c.workspace_id = ? AND (c.ended_at = '' OR c.ended_at > ?) ORDER BY m.seq DESC`, workspaceID, fmtV1Time(v.clock().Add(-v1.CallsKept)))
	if err != nil {
		return nil, err
	}
	out := []v1.Message{}
	for _, id := range ids {
		m, err := v.callMessage(ctx, v.d.db, workspaceID, id)
		if errors.Is(err, store.ErrNotFound) || errors.Is(err, sql.ErrNoRows) {
			continue // deleted meanwhile
		}
		if err != nil {
			return nil, err
		}
		out = append(out, m)
	}
	return out, nil
}

func (v *V1) LateCalls(ctx context.Context, now time.Time, limit int) ([]v1.LateCall, error) {
	rows, err := v.d.db.QueryContext(ctx, `SELECT c.workspace_id, c.message_id FROM v1_calls c JOIN v1_workspaces w ON w.id = c.workspace_id
		WHERE c.due <> '' AND c.late_at = '' AND c.ended_at = '' AND c.due <= ? AND w.archived_at = '' ORDER BY c.due LIMIT ?`, fmtV1Time(now), limit)
	if err != nil {
		return nil, err
	}
	var late []v1.LateCall
	for rows.Next() {
		var l v1.LateCall
		if err := rows.Scan(&l.WorkspaceID, &l.Message.ID); err != nil {
			rows.Close()
			return nil, err
		}
		late = append(late, l)
	}
	rows.Close()
	if err := rows.Err(); err != nil {
		return nil, err
	}
	out := late[:0]
	for _, l := range late {
		// Marked before it is told: ended meanwhile, or told by another server on this database, it is not told again.
		r, err := v.d.db.ExecContext(ctx, `UPDATE v1_calls SET late_at = ? WHERE workspace_id = ? AND message_id = ? AND late_at = '' AND ended_at = ''`, fmtV1Time(now), l.WorkspaceID, l.Message.ID)
		if err != nil {
			return out, err
		}
		if n, err := r.RowsAffected(); err != nil || n == 0 {
			continue
		}
		if l.Message, err = v.callMessage(ctx, v.d.db, l.WorkspaceID, l.Message.ID); err != nil {
			return out, err
		}
		out = append(out, l)
	}
	return out, nil
}
