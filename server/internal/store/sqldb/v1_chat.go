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

// Chat (protocol v1 section 11): channels, direct messages and messages.

type channelRow struct {
	id, kind, name string
	view, send     *[]string // nil: everyone
	a, b           string    // a direct message's two members, in order
	version        int64
}

const channelCols = `id, kind, name, view_roles, send_roles, member_a, member_b, version`

func scanChannel(r rowScanner) (channelRow, error) {
	var c channelRow
	var view, send sql.NullString
	err := r.Scan(&c.id, &c.kind, &c.name, &view, &send, &c.a, &c.b, &c.version)
	if errors.Is(err, sql.ErrNoRows) {
		return c, store.ErrNotFound
	}
	if err != nil {
		return c, err
	}
	for _, x := range []struct {
		raw sql.NullString
		to  **[]string
	}{{view, &c.view}, {send, &c.send}} {
		if x.raw.Valid {
			var ids []string
			if err := json.Unmarshal([]byte(x.raw.String), &ids); err != nil {
				return c, err
			}
			*x.to = &ids
		}
	}
	return c, nil
}

// roleJSON stores a role list: NULL for everyone.
func roleJSON(l *[]string) any {
	if l == nil {
		return nil
	}
	b, _ := json.Marshal(*l)
	return string(b)
}

func rolesOf(acc perm.Workspace, member string) []string {
	return append([]string{perm.Base}, acc.Members[member]...)
}

func holds(list *[]string, roles []string) bool {
	if list == nil {
		return true
	}
	for _, r := range roles {
		for _, l := range *list {
			if r == l {
				return true
			}
		}
	}
	return false
}

func isMember(acc perm.Workspace, member string) bool {
	_, ok := acc.Members[member]
	return ok || member == acc.Leader
}

// sees reports whether member sees channel c (protocol 11.1, 11.2).
func sees(acc perm.Workspace, member string, c channelRow) bool {
	if !isMember(acc, member) {
		return false
	}
	if c.kind == v1.KindDM {
		return member == c.a || member == c.b
	}
	return member == acc.Leader || holds(c.view, rolesOf(acc, member))
}

// mayDM reports whether a and b may have direct messages: always, unless the
// workspace turned members' off; then one of them leads or manages members.
func mayDM(ws v1.Workspace, acc perm.Workspace, a, b string) bool {
	if ws.MemberDMs {
		return true
	}
	for _, m := range []string{a, b} {
		if m == acc.Leader || acc.Has(m, perm.ManageMembers) {
			return true
		}
	}
	return false
}

// speaks reports whether member may send in channel c now.
func speaks(ws v1.Workspace, acc perm.Workspace, member string, c channelRow) bool {
	if ws.ArchivedAt != nil || !sees(acc, member, c) || !acc.Has(member, perm.SendMessages) {
		return false
	}
	if c.kind == v1.KindDM {
		return isMember(acc, c.a) && isMember(acc, c.b) && mayDM(ws, acc, c.a, c.b)
	}
	if member == acc.Leader {
		return true
	}
	if c.send != nil && len(*c.send) == 0 {
		return false // the leader alone speaks
	}
	return holds(c.send, rolesOf(acc, member))
}

func dmID(a, b string) (string, string, string) {
	if b < a {
		a, b = b, a
	}
	return "dm:" + a + ":" + b, a, b
}

// ensureLobby makes the lobby of a workspace that does not have it yet.
func (v *V1) ensureLobby(ctx context.Context, tx *Tx, workspaceID string) error {
	_, err := tx.ExecContext(ctx, `INSERT INTO v1_channels (workspace_id, id, kind, name, name_key, version, created_at)
		VALUES (?,?,?,?,?,1,?) ON CONFLICT (workspace_id, id) DO NOTHING`,
		workspaceID, v1.Lobby, v1.KindChannel, v1.LobbyName, nameKey(v1.LobbyName), fmtV1Time(v.clock()))
	return err
}

func nameKey(name string) string { return strings.ToLower(strings.TrimSpace(name)) }

func (v *V1) channelRow(ctx context.Context, q querier, workspaceID, id string) (channelRow, error) {
	return scanChannel(q.QueryRowContext(ctx, `SELECT `+channelCols+` FROM v1_channels WHERE workspace_id = ? AND id = ?`, workspaceID, id))
}

// view is channel c as member sees it, with their read position.
func (v *V1) view(ctx context.Context, q querier, ws v1.Workspace, acc perm.Workspace, member string, c channelRow) (v1.Channel, error) {
	out := v1.Channel{ID: c.id, Kind: c.kind, Version: c.version, CanSend: speaks(ws, acc, member, c)}
	if c.kind == v1.KindDM {
		out.Member = c.a
		if member == c.a {
			out.Member = c.b
		}
	} else {
		out.Name = c.name
		if member == acc.Leader || acc.Has(member, perm.ManageChannels) {
			if c.view != nil {
				out.ViewRoles = append([]string{}, *c.view...)
			}
			if c.send != nil {
				out.SendRoles = append([]string{}, *c.send...)
			}
		}
	}
	if err := q.QueryRowContext(ctx, `SELECT COALESCE(MAX(seq), 0) FROM v1_messages WHERE workspace_id = ? AND channel_id = ?`, ws.ID, c.id).Scan(&out.LastSeq); err != nil {
		return out, err
	}
	err := q.QueryRowContext(ctx, `SELECT seq FROM v1_reads WHERE workspace_id = ? AND channel_id = ? AND member_id = ?`, ws.ID, c.id, member).Scan(&out.ReadSeq)
	if err != nil && !errors.Is(err, sql.ErrNoRows) {
		return out, err
	}
	err = q.QueryRowContext(ctx, `SELECT COUNT(*) FROM v1_messages WHERE workspace_id = ? AND channel_id = ? AND seq > ? AND author <> ? AND deleted = 0`,
		ws.ID, c.id, out.ReadSeq, member).Scan(&out.Unread)
	return out, err
}

func (v *V1) Channels(ctx context.Context, workspaceID, actor string) ([]v1.Channel, error) {
	tx, ws, acc, err := v.begin(ctx, workspaceID)
	if err != nil {
		return nil, err
	}
	defer tx.Rollback()
	if !isMember(acc, actor) {
		return nil, store.ErrForbidden
	}
	if err := v.ensureLobby(ctx, tx, ws.ID); err != nil {
		return nil, err
	}
	rows, err := tx.QueryContext(ctx, `SELECT `+channelCols+` FROM v1_channels WHERE workspace_id = ?`, ws.ID)
	if err != nil {
		return nil, err
	}
	var all []channelRow
	for rows.Next() {
		c, err := scanChannel(rows)
		if err != nil {
			rows.Close()
			return nil, err
		}
		all = append(all, c)
	}
	rows.Close()
	if err := rows.Err(); err != nil {
		return nil, err
	}
	out := []v1.Channel{}
	for _, c := range all {
		if !sees(acc, actor, c) {
			continue
		}
		ch, err := v.view(ctx, tx, ws, acc, actor, c)
		if err != nil {
			return nil, err
		}
		out = append(out, ch)
	}
	// The lobby first, then channels by name, then direct messages.
	sort.SliceStable(out, func(i, j int) bool {
		rank := func(c v1.Channel) int {
			switch {
			case c.ID == v1.Lobby:
				return 0
			case c.Kind == v1.KindChannel:
				return 1
			}
			return 2
		}
		if rank(out[i]) != rank(out[j]) {
			return rank(out[i]) < rank(out[j])
		}
		return out[i].Name+out[i].Member < out[j].Name+out[j].Member
	})
	return out, tx.Commit()
}

// roleList checks a list of roles against the workspace: nil for everyone.
func roleList(acc perm.Workspace, l *v1.RoleList) (*[]string, error) {
	if l == nil || l.All {
		return nil, nil
	}
	ids := []string{}
	seen := map[string]bool{}
	for _, id := range l.IDs {
		if _, ok := acc.Roles[id]; !ok {
			return nil, store.ErrInvalid
		}
		if !seen[id] {
			seen[id] = true
			ids = append(ids, id)
		}
	}
	return &ids, nil
}

func (v *V1) CreateChannel(ctx context.Context, workspaceID, actor string, in v1.ChannelInput) (v1.Channel, bool, error) {
	name, err := clean(in.Name, v1.MaxChannelName)
	if err != nil || !fieldPattern.MatchString(in.ID) || in.ID == v1.Lobby {
		return v1.Channel{}, false, store.ErrInvalid
	}
	tx, ws, acc, err := v.begin(ctx, workspaceID)
	if err != nil {
		return v1.Channel{}, false, err
	}
	defer tx.Rollback()
	if !acc.Has(actor, perm.ManageChannels) {
		return v1.Channel{}, false, store.ErrForbidden
	}
	if ws.ArchivedAt != nil {
		return v1.Channel{}, false, store.ErrArchived
	}
	if c, err := v.channelRow(ctx, tx, ws.ID, in.ID); err == nil {
		ch, err := v.view(ctx, tx, ws, acc, actor, c)
		return ch, false, err
	} else if !errors.Is(err, store.ErrNotFound) {
		return v1.Channel{}, false, err
	}
	view, err := roleList(acc, in.ViewRoles)
	if err != nil {
		return v1.Channel{}, false, err
	}
	send, err := roleList(acc, in.SendRoles)
	if err != nil {
		return v1.Channel{}, false, err
	}
	if err := v.ensureLobby(ctx, tx, ws.ID); err != nil {
		return v1.Channel{}, false, err
	}
	if taken, err := v.nameTaken(ctx, tx, ws.ID, name, ""); err != nil || taken {
		if err == nil {
			err = v1.ErrNameTaken
		}
		return v1.Channel{}, false, err
	}
	c := channelRow{id: in.ID, kind: v1.KindChannel, name: name, view: view, send: send, version: 1}
	if _, err := tx.ExecContext(ctx, `INSERT INTO v1_channels (workspace_id, id, kind, name, name_key, view_roles, send_roles, version, created_at)
		VALUES (?,?,?,?,?,?,?,1,?)`, ws.ID, c.id, c.kind, c.name, nameKey(c.name), roleJSON(view), roleJSON(send), fmtV1Time(v.clock())); err != nil {
		return v1.Channel{}, false, err
	}
	ch, err := v.view(ctx, tx, ws, acc, actor, c)
	if err != nil {
		return v1.Channel{}, false, err
	}
	return ch, true, tx.Commit()
}

func (v *V1) nameTaken(ctx context.Context, q querier, workspaceID, name, except string) (bool, error) {
	var n int
	err := q.QueryRowContext(ctx, `SELECT COUNT(*) FROM v1_channels WHERE workspace_id = ? AND kind = ? AND name_key = ? AND id <> ?`,
		workspaceID, v1.KindChannel, nameKey(name), except).Scan(&n)
	return n > 0, err
}

func (v *V1) UpdateChannel(ctx context.Context, workspaceID, actor, id string, u v1.ChannelUpdate, baseVersion int64) (v1.Channel, error) {
	tx, ws, acc, err := v.begin(ctx, workspaceID)
	if err != nil {
		return v1.Channel{}, err
	}
	defer tx.Rollback()
	if !acc.Has(actor, perm.ManageChannels) {
		return v1.Channel{}, store.ErrForbidden
	}
	if ws.ArchivedAt != nil {
		return v1.Channel{}, store.ErrArchived
	}
	if id == v1.Lobby {
		if err := v.ensureLobby(ctx, tx, ws.ID); err != nil {
			return v1.Channel{}, err
		}
	}
	c, err := v.channelRow(ctx, tx, ws.ID, id)
	if err != nil {
		return v1.Channel{}, err
	}
	if c.kind == v1.KindDM || (id == v1.Lobby && (u.ViewRoles != nil || u.SendRoles != nil)) {
		return v1.Channel{}, store.ErrInvalid
	}
	if c.version != baseVersion {
		ch, err := v.view(ctx, tx, ws, acc, actor, c)
		if err != nil {
			return v1.Channel{}, err
		}
		return v1.Channel{}, v1.StaleChannelError{Channel: ch}
	}
	if u.Name != nil {
		name, err := clean(*u.Name, v1.MaxChannelName)
		if err != nil {
			return v1.Channel{}, err
		}
		if taken, err := v.nameTaken(ctx, tx, ws.ID, name, c.id); err != nil || taken {
			if err == nil {
				err = v1.ErrNameTaken
			}
			return v1.Channel{}, err
		}
		c.name = name
	}
	if u.ViewRoles != nil {
		if c.view, err = roleList(acc, u.ViewRoles); err != nil {
			return v1.Channel{}, err
		}
	}
	if u.SendRoles != nil {
		if c.send, err = roleList(acc, u.SendRoles); err != nil {
			return v1.Channel{}, err
		}
	}
	c.version++
	if _, err := tx.ExecContext(ctx, `UPDATE v1_channels SET name = ?, name_key = ?, view_roles = ?, send_roles = ?, version = ? WHERE workspace_id = ? AND id = ?`,
		c.name, nameKey(c.name), roleJSON(c.view), roleJSON(c.send), c.version, ws.ID, c.id); err != nil {
		return v1.Channel{}, err
	}
	ch, err := v.view(ctx, tx, ws, acc, actor, c)
	if err != nil {
		return v1.Channel{}, err
	}
	return ch, tx.Commit()
}

func (v *V1) DeleteChannel(ctx context.Context, workspaceID, actor, id string) error {
	tx, ws, acc, err := v.begin(ctx, workspaceID)
	if err != nil {
		return err
	}
	defer tx.Rollback()
	if !acc.Has(actor, perm.ManageChannels) {
		return store.ErrForbidden
	}
	if ws.ArchivedAt != nil {
		return store.ErrArchived
	}
	c, err := v.channelRow(ctx, tx, ws.ID, id)
	if err != nil {
		return err
	}
	if c.id == v1.Lobby || c.kind == v1.KindDM {
		return store.ErrInvalid
	}
	for _, q := range []string{
		`DELETE FROM v1_reactions WHERE workspace_id = ? AND message_id IN (SELECT id FROM v1_messages WHERE workspace_id = ? AND channel_id = ?)`,
	} {
		if _, err := tx.ExecContext(ctx, q, ws.ID, ws.ID, c.id); err != nil {
			return err
		}
	}
	for _, table := range []string{"v1_messages", "v1_reads"} {
		if _, err := tx.ExecContext(ctx, `DELETE FROM `+table+` WHERE workspace_id = ? AND channel_id = ?`, ws.ID, c.id); err != nil {
			return err
		}
	}
	if _, err := tx.ExecContext(ctx, `DELETE FROM v1_channels WHERE workspace_id = ? AND id = ?`, ws.ID, c.id); err != nil {
		return err
	}
	return tx.Commit()
}

func (v *V1) DirectMessages(ctx context.Context, workspaceID, actor, member string) (v1.Channel, bool, error) {
	tx, ws, acc, err := v.begin(ctx, workspaceID)
	if err != nil {
		return v1.Channel{}, false, err
	}
	defer tx.Rollback()
	if !isMember(acc, actor) {
		return v1.Channel{}, false, store.ErrForbidden
	}
	if member == actor {
		return v1.Channel{}, false, store.ErrInvalid
	}
	if !isMember(acc, member) {
		return v1.Channel{}, false, store.ErrNotFound
	}
	id, a, b := dmID(actor, member)
	c, err := v.channelRow(ctx, tx, ws.ID, id)
	created := false
	if errors.Is(err, store.ErrNotFound) {
		if !mayDM(ws, acc, a, b) {
			return v1.Channel{}, false, store.ErrForbidden
		}
		if ws.ArchivedAt != nil {
			return v1.Channel{}, false, store.ErrArchived
		}
		c = channelRow{id: id, kind: v1.KindDM, a: a, b: b, version: 1}
		if _, err := tx.ExecContext(ctx, `INSERT INTO v1_channels (workspace_id, id, kind, name, name_key, member_a, member_b, version, created_at)
			VALUES (?,?,?,'','',?,?,1,?)`, ws.ID, id, v1.KindDM, a, b, fmtV1Time(v.clock())); err != nil {
			return v1.Channel{}, false, err
		}
		created = true
	} else if err != nil {
		return v1.Channel{}, false, err
	}
	ch, err := v.view(ctx, tx, ws, acc, actor, c)
	if err != nil {
		return v1.Channel{}, false, err
	}
	return ch, created, tx.Commit()
}

// What a message stores besides its columns.
type messageBody struct {
	Text     string           `json:"text,omitempty"`
	Mentions []string         `json:"mentions,omitempty"`
	Files    []v1.MessageFile `json:"files,omitempty"`
	Ref      *v1.MessageRef   `json:"ref,omitempty"`
	ReplyTo  string           `json:"reply_to,omitempty"`
	Call     bool             `json:"call,omitempty"` // there is a row in v1_calls (11.6)
}

const messageCols = `id, channel_id, seq, author, at, body, edited_at, deleted`

func scanMessage(r rowScanner) (v1.Message, error) {
	var m v1.Message
	var at, body, edited string
	var deleted int
	err := r.Scan(&m.ID, &m.Channel, &m.Seq, &m.Author, &at, &body, &edited, &deleted)
	if errors.Is(err, sql.ErrNoRows) {
		return m, store.ErrNotFound
	}
	if err != nil {
		return m, err
	}
	m.At = parseTime(at)
	if edited != "" {
		t := parseTime(edited)
		m.EditedAt = &t
	}
	m.Deleted = deleted != 0
	if !m.Deleted {
		var b messageBody
		if err := json.Unmarshal([]byte(body), &b); err != nil {
			return m, err
		}
		m.Text, m.Mentions, m.Files, m.Ref, m.ReplyTo = b.Text, b.Mentions, b.Files, b.Ref, b.ReplyTo
		if b.Call {
			m.Call = &v1.Call{} // filled in by addTo
		}
	}
	return m, nil
}

func (v *V1) Messages(ctx context.Context, workspaceID, actor, channel string, before, after int64, limit int) ([]v1.Message, bool, error) {
	if limit <= 0 {
		limit = v1.DefaultPage
	}
	if limit > v1.MaxMessagesPage {
		limit = v1.MaxMessagesPage
	}
	ws, err := v.Workspace(ctx, workspaceID)
	if err != nil {
		return nil, false, err
	}
	acc, err := v.Access(ctx, workspaceID)
	if err != nil {
		return nil, false, err
	}
	c, err := v.channelRow(ctx, v.d.db, ws.ID, channel)
	if errors.Is(err, store.ErrNotFound) && channel == v1.Lobby {
		c, err = channelRow{id: v1.Lobby, kind: v1.KindChannel, name: v1.LobbyName, version: 1}, nil
	}
	if err != nil {
		return nil, false, err
	}
	if !sees(acc, actor, c) {
		return nil, false, store.ErrNotFound
	}
	q, args, newest := `SELECT `+messageCols+` FROM v1_messages WHERE workspace_id = ? AND channel_id = ?`, []any{ws.ID, c.id}, true
	switch {
	case after > 0:
		q, args, newest = q+` AND seq > ? ORDER BY seq LIMIT ?`, append(args, after, limit+1), false
	case before > 0:
		q, args = q+` AND seq < ? ORDER BY seq DESC LIMIT ?`, append(args, before, limit+1)
	default:
		q, args = q+` ORDER BY seq DESC LIMIT ?`, append(args, limit+1)
	}
	rows, err := v.d.db.QueryContext(ctx, q, args...)
	if err != nil {
		return nil, false, err
	}
	var out []v1.Message
	for rows.Next() {
		m, err := scanMessage(rows)
		if err != nil {
			rows.Close()
			return nil, false, err
		}
		out = append(out, m)
	}
	rows.Close()
	if err := rows.Err(); err != nil {
		return nil, false, err
	}
	more := len(out) > limit
	if more {
		out = out[:limit]
	}
	if newest {
		for i, j := 0, len(out)-1; i < j; i, j = i+1, j-1 {
			out[i], out[j] = out[j], out[i]
		}
	}
	for i := range out {
		if err = v.addTo(ctx, v.d.db, ws.ID, &out[i]); err != nil {
			return nil, false, err
		}
		if out[i], err = v.messageFor(ctx, acc, ws.ID, actor, out[i]); err != nil {
			return nil, false, err
		}
	}
	if out == nil {
		out = []v1.Message{}
	}
	return out, more, nil
}

// addTo reads what is kept beside a message: its reactions, and its call (11.6).
func (v *V1) addTo(ctx context.Context, q querier, workspaceID string, m *v1.Message) error {
	var err error
	if m.Reactions, err = v.reactions(ctx, q, workspaceID, m.ID); err != nil || m.Call == nil {
		return err
	}
	m.Call, err = v.call(ctx, q, workspaceID, m)
	return err
}

func (v *V1) reactions(ctx context.Context, q querier, workspaceID, message string) (map[string][]string, error) {
	rows, err := q.QueryContext(ctx, `SELECT emoji, member_id FROM v1_reactions WHERE workspace_id = ? AND message_id = ? ORDER BY emoji, at, member_id`, workspaceID, message)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	out := map[string][]string{}
	for rows.Next() {
		var e, m string
		if err := rows.Scan(&e, &m); err != nil {
			return nil, err
		}
		out[e] = append(out[e], m)
	}
	return out, rows.Err()
}

func (v *V1) MessageFor(ctx context.Context, workspaceID, reader string, m v1.Message) (v1.Message, error) {
	acc, err := v.Access(ctx, workspaceID)
	if err != nil {
		return m, err
	}
	return v.messageFor(ctx, acc, workspaceID, reader, m)
}

// messageFor hides a feature the reader cannot see (protocol 11.3).
func (v *V1) messageFor(ctx context.Context, acc perm.Workspace, workspaceID, reader string, m v1.Message) (v1.Message, error) {
	m.Call = callFor(acc, reader, m)
	if m.Ref == nil || m.Ref.Kind != "feature" {
		return m, nil
	}
	hidden := &v1.MessageRef{Kind: "feature", Hidden: true}
	layers, err := v.layerMap(ctx, v.d.db, workspaceID)
	if err != nil {
		return m, err
	}
	l, ok := layers[m.Ref.Layer]
	if !ok || isDeleted(l) {
		m.Ref = hidden
		return m, nil
	}
	var owner, layer string
	err = v.d.db.QueryRowContext(ctx, `SELECT owner, layer_id FROM v1_rows WHERE workspace_id = ? AND id = ?`, workspaceID, m.Ref.Row).Scan(&owner, &layer)
	if err != nil && !errors.Is(err, sql.ErrNoRows) {
		return m, err
	}
	// The row must be on the layer named: a visible layer does not open another's row.
	if owner == "" || layer != m.Ref.Layer || !acc.CanSeeRow(reader, m.Ref.Layer, owner) {
		m.Ref = hidden
	}
	return m, nil
}

func (v *V1) PostMessage(ctx context.Context, workspaceID, actor, channel string, in v1.MessageInput) (v1.Message, bool, error) {
	if !fieldPattern.MatchString(in.ID) {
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
		if old.Author != actor {
			return v1.Message{}, false, store.ErrConflict
		}
		if err := v.addTo(ctx, tx, ws.ID, &old); err != nil {
			return v1.Message{}, false, err
		}
		return old, false, tx.Commit()
	} else if !errors.Is(err, store.ErrNotFound) {
		return v1.Message{}, false, err
	}
	if channel == v1.Lobby {
		if err := v.ensureLobby(ctx, tx, ws.ID); err != nil {
			return v1.Message{}, false, err
		}
	}
	c, err := v.channelRow(ctx, tx, ws.ID, channel)
	if err != nil {
		return v1.Message{}, false, err
	}
	if !sees(acc, actor, c) {
		return v1.Message{}, false, store.ErrNotFound
	}
	if ws.ArchivedAt != nil {
		return v1.Message{}, false, store.ErrArchived
	}
	if !speaks(ws, acc, actor, c) {
		return v1.Message{}, false, store.ErrForbidden
	}
	if err := v.checkMessage(ctx, tx, ws, acc, actor, c, in); err != nil {
		return v1.Message{}, false, err
	}
	if _, err := tx.ExecContext(ctx, `UPDATE v1_workspaces SET last_message_seq = last_message_seq + 1 WHERE id = ?`, ws.ID); err != nil {
		return v1.Message{}, false, err
	}
	m := v1.Message{ID: in.ID, Channel: c.id, Author: actor, At: v.clock(), Text: in.Text, Mentions: in.Mentions, Files: in.Files, Ref: in.Ref, ReplyTo: in.ReplyTo, Reactions: map[string][]string{}}
	if err := tx.QueryRowContext(ctx, `SELECT last_message_seq FROM v1_workspaces WHERE id = ?`, ws.ID).Scan(&m.Seq); err != nil {
		return v1.Message{}, false, err
	}
	body, err := json.Marshal(messageBody{Text: m.Text, Mentions: m.Mentions, Files: m.Files, Ref: m.Ref, ReplyTo: m.ReplyTo})
	if err != nil {
		return v1.Message{}, false, err
	}
	if _, err := tx.ExecContext(ctx, `INSERT INTO v1_messages (workspace_id, id, channel_id, seq, author, at, body, edited_at, deleted) VALUES (?,?,?,?,?,?,?,'',0)`,
		ws.ID, m.ID, m.Channel, m.Seq, m.Author, fmtV1Time(m.At), string(body)); err != nil {
		return v1.Message{}, false, err
	}
	return m, true, tx.Commit()
}

// checkMessage checks what a message carries (protocol 11.3).
func (v *V1) checkMessage(ctx context.Context, tx *Tx, ws v1.Workspace, acc perm.Workspace, actor string, c channelRow, in v1.MessageInput) error {
	if utf8.RuneCountInString(in.Text) > v1.MaxMessageText || len(in.Files) > v1.MaxMessageFiles {
		return store.ErrInvalid
	}
	if strings.TrimSpace(in.Text) == "" && len(in.Files) == 0 && in.Ref == nil {
		return store.ErrInvalid
	}
	for _, m := range in.Mentions {
		if !sees(acc, m, c) {
			return store.ErrInvalid
		}
	}
	if r := in.Ref; r != nil {
		switch r.Kind {
		case "place":
			if r.Lon == nil || r.Lat == nil || *r.Lon < -180 || *r.Lon > 180 || *r.Lat < -90 || *r.Lat > 90 {
				return store.ErrInvalid
			}
		case "feature":
			if r.Layer == "" || r.Row == "" {
				return store.ErrInvalid
			}
		default:
			return store.ErrInvalid
		}
		r.Hidden = false
	}
	if in.ReplyTo != "" {
		var n int
		if err := tx.QueryRowContext(ctx, `SELECT COUNT(*) FROM v1_messages WHERE workspace_id = ? AND id = ? AND channel_id = ?`, ws.ID, in.ReplyTo, c.id).Scan(&n); err != nil {
			return err
		}
		if n == 0 {
			return store.ErrInvalid
		}
	}
	return v.checkFiles(ctx, tx, ws.ID, acc, actor, in.Files)
}

// checkFiles checks the files a message or a task report carries (protocol
// 11.3, 14.3): uploaded, as they say they are, and the sender's to send.
func (v *V1) checkFiles(ctx context.Context, tx *Tx, workspaceID string, acc perm.Workspace, actor string, files []v1.MessageFile) error {
	for _, f := range files {
		if !shaPattern.MatchString(f.SHA256) || (f.Thumb != "" && !shaPattern.MatchString(f.Thumb)) || f.Size < 0 ||
			checkAttachmentField("type", mustJSON(f.Type)) != "" || f.Name == "" || utf8.RuneCountInString(f.Name) > 255 ||
			f.DurationMS < 0 || f.DurationMS > v1.MaxVoiceMS {
			return store.ErrInvalid
		}
		for _, sha := range []string{f.SHA256, f.Thumb} {
			if sha == "" {
				continue
			}
			var by, typ string
			var size int64
			err := tx.QueryRowContext(ctx, `SELECT created_by, size, type FROM v1_files WHERE workspace_id = ? AND sha256 = ?`, workspaceID, sha).Scan(&by, &size, &typ)
			if errors.Is(err, sql.ErrNoRows) {
				return v1.NotUploadedError{SHA256: sha}
			}
			if err != nil {
				return err
			}
			// What the message says of its file is what was uploaded.
			if sha == f.SHA256 && (size != f.Size || typ != f.Type) {
				return store.ErrInvalid
			}
			if by == actor {
				continue
			}
			// Knowing a hash is not having the file: only one the sender may download goes out.
			ok, err := v.fileVisible(ctx, tx, workspaceID, acc, actor, sha)
			if err != nil {
				return err
			}
			if !ok {
				return store.ErrForbidden
			}
		}
	}
	return nil
}

// message reads one message of a channel actor sees, with its reactions.
func (v *V1) message(ctx context.Context, tx *Tx, acc perm.Workspace, ws v1.Workspace, actor, channel, id string) (channelRow, v1.Message, error) {
	c, err := v.channelRow(ctx, tx, ws.ID, channel)
	if err != nil {
		return c, v1.Message{}, err
	}
	if !sees(acc, actor, c) {
		return c, v1.Message{}, store.ErrNotFound
	}
	m, err := scanMessage(tx.QueryRowContext(ctx, `SELECT `+messageCols+` FROM v1_messages WHERE workspace_id = ? AND id = ? AND channel_id = ?`, ws.ID, id, c.id))
	if err != nil {
		return c, m, err
	}
	err = v.addTo(ctx, tx, ws.ID, &m)
	return c, m, err
}

func (v *V1) EditMessage(ctx context.Context, workspaceID, actor, channel, id, text string) (v1.Message, error) {
	tx, ws, acc, err := v.begin(ctx, workspaceID)
	if err != nil {
		return v1.Message{}, err
	}
	defer tx.Rollback()
	_, m, err := v.message(ctx, tx, acc, ws, actor, channel, id)
	if err != nil {
		return v1.Message{}, err
	}
	if m.Deleted {
		return v1.Message{}, store.ErrNotFound
	}
	if m.Author != actor {
		return v1.Message{}, store.ErrForbidden
	}
	if ws.ArchivedAt != nil {
		return v1.Message{}, store.ErrArchived
	}
	now := v.clock()
	if now.Sub(m.At) > v1.MessageEditGrace {
		return v1.Message{}, v1.ErrTooLate
	}
	if utf8.RuneCountInString(text) > v1.MaxMessageText || (strings.TrimSpace(text) == "" && len(m.Files) == 0 && m.Ref == nil && m.Call == nil) {
		return v1.Message{}, store.ErrInvalid
	}
	m.Text, m.EditedAt = text, &now
	body, err := json.Marshal(messageBody{Text: m.Text, Mentions: m.Mentions, Files: m.Files, Ref: m.Ref, ReplyTo: m.ReplyTo, Call: m.Call != nil})
	if err != nil {
		return v1.Message{}, err
	}
	if _, err := tx.ExecContext(ctx, `UPDATE v1_messages SET body = ?, edited_at = ? WHERE workspace_id = ? AND id = ?`, string(body), fmtV1Time(now), ws.ID, m.ID); err != nil {
		return v1.Message{}, err
	}
	return m, tx.Commit()
}

func (v *V1) DeleteMessage(ctx context.Context, workspaceID, actor, channel, id string) (v1.Message, error) {
	tx, ws, acc, err := v.begin(ctx, workspaceID)
	if err != nil {
		return v1.Message{}, err
	}
	defer tx.Rollback()
	c, m, err := v.message(ctx, tx, acc, ws, actor, channel, id)
	if err != nil {
		return v1.Message{}, err
	}
	if m.Author != actor && (c.kind == v1.KindDM || !acc.Has(actor, perm.DeleteMessages)) {
		return v1.Message{}, store.ErrForbidden
	}
	if ws.ArchivedAt != nil {
		return v1.Message{}, store.ErrArchived
	}
	if m.Call != nil && m.Call.EndedAt == nil {
		return v1.Message{}, v1.ErrOpenCall
	}
	for _, table := range []string{"v1_calls", "v1_call_answers"} {
		if _, err := tx.ExecContext(ctx, `DELETE FROM `+table+` WHERE workspace_id = ? AND message_id = ?`, ws.ID, m.ID); err != nil {
			return v1.Message{}, err
		}
	}
	// A deleted message keeps nothing of what it said, its files neither (protocol 11.3, 11.4).
	if _, err := tx.ExecContext(ctx, `UPDATE v1_messages SET body = '{}', deleted = 1 WHERE workspace_id = ? AND id = ?`, ws.ID, m.ID); err != nil {
		return v1.Message{}, err
	}
	if _, err := tx.ExecContext(ctx, `DELETE FROM v1_reactions WHERE workspace_id = ? AND message_id = ?`, ws.ID, m.ID); err != nil {
		return v1.Message{}, err
	}
	gone := v1.Message{ID: m.ID, Seq: m.Seq, Channel: m.Channel, Author: m.Author, At: m.At, Deleted: true, Reactions: map[string][]string{}}
	return gone, tx.Commit()
}

func (v *V1) React(ctx context.Context, workspaceID, actor, channel, id, emoji string, on bool) (v1.Message, error) {
	if !v1.Reactions[emoji] {
		return v1.Message{}, store.ErrInvalid
	}
	tx, ws, acc, err := v.begin(ctx, workspaceID)
	if err != nil {
		return v1.Message{}, err
	}
	defer tx.Rollback()
	_, m, err := v.message(ctx, tx, acc, ws, actor, channel, id)
	if err != nil {
		return v1.Message{}, err
	}
	if m.Deleted {
		return v1.Message{}, store.ErrNotFound
	}
	if ws.ArchivedAt != nil {
		return v1.Message{}, store.ErrArchived
	}
	if on {
		_, err = tx.ExecContext(ctx, `INSERT INTO v1_reactions (workspace_id, message_id, emoji, member_id, at) VALUES (?,?,?,?,?)
			ON CONFLICT (workspace_id, message_id, emoji, member_id) DO NOTHING`, ws.ID, m.ID, emoji, actor, fmtV1Time(v.clock()))
	} else {
		_, err = tx.ExecContext(ctx, `DELETE FROM v1_reactions WHERE workspace_id = ? AND message_id = ? AND emoji = ? AND member_id = ?`, ws.ID, m.ID, emoji, actor)
	}
	if err != nil {
		return v1.Message{}, err
	}
	if m.Reactions, err = v.reactions(ctx, tx, ws.ID, m.ID); err != nil {
		return v1.Message{}, err
	}
	return m, tx.Commit()
}

func (v *V1) MarkRead(ctx context.Context, workspaceID, actor, channel string, seq int64) error {
	tx, ws, acc, err := v.begin(ctx, workspaceID)
	if err != nil {
		return err
	}
	defer tx.Rollback()
	if channel == v1.Lobby {
		if err := v.ensureLobby(ctx, tx, ws.ID); err != nil {
			return err
		}
	}
	c, err := v.channelRow(ctx, tx, ws.ID, channel)
	if err != nil {
		return err
	}
	if !sees(acc, actor, c) {
		return store.ErrNotFound
	}
	// Not past the newest message: later ones would never count as unread.
	var last int64
	if err := tx.QueryRowContext(ctx, `SELECT COALESCE(MAX(seq), 0) FROM v1_messages WHERE workspace_id = ? AND channel_id = ?`, ws.ID, c.id).Scan(&last); err != nil {
		return err
	}
	seq = min(seq, last)
	if _, err := tx.ExecContext(ctx, `INSERT INTO v1_reads (workspace_id, channel_id, member_id, seq) VALUES (?,?,?,?)
		ON CONFLICT (workspace_id, channel_id, member_id) DO UPDATE SET seq = CASE WHEN excluded.seq > v1_reads.seq THEN excluded.seq ELSE v1_reads.seq END`,
		ws.ID, c.id, actor, seq); err != nil {
		return err
	}
	return tx.Commit()
}

func (v *V1) Audience(ctx context.Context, workspaceID, channel string) ([]string, error) {
	acc, err := v.Access(ctx, workspaceID)
	if err != nil {
		return nil, err
	}
	c, err := v.channelRow(ctx, v.d.db, workspaceID, channel)
	if errors.Is(err, store.ErrNotFound) && channel == v1.Lobby {
		c, err = channelRow{id: v1.Lobby, kind: v1.KindChannel}, nil
	}
	if err != nil {
		return nil, err
	}
	var out []string
	for m := range acc.Members {
		if sees(acc, m, c) {
			out = append(out, m)
		}
	}
	if _, ok := acc.Members[acc.Leader]; !ok && sees(acc, acc.Leader, c) {
		out = append(out, acc.Leader)
	}
	sort.Strings(out)
	return out, nil
}

// fileVisible reports whether actor may download file sha (protocol 9.2,
// 11.4, 14.3): an attachment row, a message or a task report actor sees
// names it.
func (v *V1) fileVisible(ctx context.Context, q querier, workspaceID string, acc perm.Workspace, actor, sha string) (bool, error) {
	layers, err := v.layerMap(ctx, q, workspaceID)
	if err != nil {
		return false, err
	}
	// The hash in the row's text narrows the search; the fields decide. A deleted attachment keeps its file to
	// nobody, as a deleted message does (review finding 3); a restored one, or another of the same file, still may.
	rs, err := q.QueryContext(ctx, `SELECT `+rowCols+` FROM v1_rows WHERE workspace_id = ? AND layer_id = ? AND fields LIKE ?`, workspaceID, v1.TableAttachments, "%"+sha+"%")
	if err != nil {
		return false, err
	}
	var all []v1.Row
	for rs.Next() {
		row, err := scanRow(rs)
		if err != nil {
			rs.Close()
			return false, err
		}
		if row.Deleted == nil || string(row.Deleted.Value) != "true" {
			all = append(all, row)
		}
	}
	err = rs.Err()
	if cerr := rs.Close(); err == nil {
		err = cerr
	}
	if err != nil {
		return false, err
	}
	for _, row := range all {
		fields := row.Fields
		if jsonString(fields["file"].Value) != sha && jsonString(fields["thumb"].Value) != sha {
			continue
		}
		target := jsonString(fields["target_layer"].Value)
		if l, ok := layers[target]; !ok || isDeleted(l) || acc.Level(actor, perm.ViewLayer, target) == perm.None {
			continue
		}
		// The row it hangs on: a deleted one keeps its files to nobody; with view_rows own, only one's own rows
		// (protocol 9.2).
		var owner, deleted string
		err := q.QueryRowContext(ctx, `SELECT owner, deleted FROM v1_rows WHERE workspace_id = ? AND id = ?`, workspaceID, jsonString(fields["target_row"].Value)).Scan(&owner, &deleted)
		if errors.Is(err, sql.ErrNoRows) {
			continue
		}
		if err != nil {
			return false, err
		}
		if deleted != "" {
			var d merge.Field
			if json.Unmarshal([]byte(deleted), &d) != nil || string(d.Value) == "true" {
				continue
			}
		}
		if acc.Level(actor, perm.ViewRows, target) != perm.All && owner != actor {
			continue
		}
		return true, nil
	}
	// A message actor sees that carries it (protocol 11.4); deleted ones keep no files.
	rows, err := q.QueryContext(ctx, `SELECT channel_id, body FROM v1_messages WHERE workspace_id = ? AND deleted = 0 AND body LIKE ?`, workspaceID, "%"+sha+"%")
	if err != nil {
		return false, err
	}
	type carried struct{ channel, body string }
	var found []carried
	for rows.Next() {
		var c carried
		if err := rows.Scan(&c.channel, &c.body); err != nil {
			rows.Close()
			return false, err
		}
		found = append(found, c)
	}
	rows.Close()
	if err := rows.Err(); err != nil {
		return false, err
	}
	for _, f := range found {
		var b messageBody
		if json.Unmarshal([]byte(f.body), &b) != nil {
			continue
		}
		names := false
		for _, file := range b.Files {
			names = names || file.SHA256 == sha || file.Thumb == sha
		}
		if !names {
			continue
		}
		c, err := v.channelRow(ctx, q, workspaceID, f.channel)
		if errors.Is(err, store.ErrNotFound) && f.channel == v1.Lobby {
			c, err = channelRow{id: v1.Lobby, kind: v1.KindChannel}, nil
		}
		if err != nil {
			continue
		}
		if sees(acc, actor, c) {
			return true, nil
		}
	}
	return v.taskFileVisible(ctx, q, workspaceID, acc, actor, sha)
}

// strings2 runs a query of one text column.
func strings2(ctx context.Context, q querier, query string, args ...any) ([]string, error) {
	rows, err := q.QueryContext(ctx, query, args...)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	var out []string
	for rows.Next() {
		var s string
		if err := rows.Scan(&s); err != nil {
			return nil, err
		}
		out = append(out, s)
	}
	return out, rows.Err()
}

// dropChannelRole takes a deleted role out of the channels' lists (protocol 11.1).
func (v *V1) dropChannelRole(ctx context.Context, tx *Tx, workspaceID, role string) error {
	rows, err := tx.QueryContext(ctx, `SELECT `+channelCols+` FROM v1_channels WHERE workspace_id = ? AND kind = ?`, workspaceID, v1.KindChannel)
	if err != nil {
		return err
	}
	var changed []channelRow
	for rows.Next() {
		c, err := scanChannel(rows)
		if err != nil {
			rows.Close()
			return err
		}
		hit := false
		for _, l := range []**[]string{&c.view, &c.send} {
			if *l == nil {
				continue
			}
			kept := []string{}
			for _, r := range **l {
				if r != role {
					kept = append(kept, r)
				}
			}
			if len(kept) != len(**l) {
				hit = true
				*l = &kept
			}
		}
		if hit {
			changed = append(changed, c)
		}
	}
	rows.Close()
	if err := rows.Err(); err != nil {
		return err
	}
	for _, c := range changed {
		if _, err := tx.ExecContext(ctx, `UPDATE v1_channels SET view_roles = ?, send_roles = ?, version = version + 1 WHERE workspace_id = ? AND id = ?`,
			roleJSON(c.view), roleJSON(c.send), workspaceID, c.id); err != nil {
			return err
		}
	}
	return nil
}
