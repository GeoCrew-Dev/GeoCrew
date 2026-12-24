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

// Tasks (protocol v1 section 14).

// reportSlack is how much older than the kept one a report may look and
// still count: the same moment sent twice comes out a little different each
// time on the server's clock (protocol 14.3).
const reportSlack = time.Minute

// What a task stores besides its columns.
type taskBody struct {
	Text     string          `json:"text"`
	Due      *time.Time      `json:"due,omitempty"`
	Geometry json.RawMessage `json:"geometry,omitempty"`
	Ref      *v1.MessageRef  `json:"ref,omitempty"`
}

// What a report stores besides its columns.
type reportBody struct {
	Note  string           `json:"note,omitempty"`
	Files []v1.MessageFile `json:"files,omitempty"`
}

// taskRow is a task as stored: everyone it was given to, those taken off it
// after the others.
type taskRow struct {
	v1.Task
	removed []v1.TaskAssignee
}

const taskCols = `id, seq, version, by_member, at, edited_at, cancelled_at, body`

func optTime(s string) *time.Time {
	if s == "" {
		return nil
	}
	t := parseTime(s)
	return &t
}

func scanTask(r rowScanner) (*taskRow, error) {
	var t taskRow
	var at, edited, cancelled, body string
	err := r.Scan(&t.ID, &t.Seq, &t.Version, &t.By, &at, &edited, &cancelled, &body)
	if errors.Is(err, sql.ErrNoRows) {
		return nil, store.ErrNotFound
	}
	if err != nil {
		return nil, err
	}
	var b taskBody
	if err := json.Unmarshal([]byte(body), &b); err != nil {
		return nil, err
	}
	t.At, t.EditedAt, t.CancelledAt = parseTime(at), optTime(edited), optTime(cancelled)
	t.Text, t.Due, t.Geometry, t.Ref = b.Text, b.Due, b.Geometry, b.Ref
	return &t, nil
}

// taskMembers adds who each task was given to, for the tasks the condition
// where picks (on v1_tasks as t).
func (v *V1) taskMembers(ctx context.Context, q querier, tasks map[string]*taskRow, where string, args ...any) error {
	rows, err := q.QueryContext(ctx, `SELECT m.task_id, m.member_id, m.state, m.at, m.body, m.removed
		FROM v1_task_members m JOIN v1_tasks t ON t.workspace_id = m.workspace_id AND t.id = m.task_id
		WHERE `+where+` ORDER BY m.task_id, m.position, m.member_id`, args...)
	if err != nil {
		return err
	}
	defer rows.Close()
	for rows.Next() {
		var task, at, body string
		var a v1.TaskAssignee
		var removed int
		if err := rows.Scan(&task, &a.Member, &a.State, &at, &body, &removed); err != nil {
			return err
		}
		var b reportBody
		if err := json.Unmarshal([]byte(body), &b); err != nil {
			return err
		}
		a.At, a.Note, a.Files = optTime(at), b.Note, b.Files
		t := tasks[task]
		switch {
		case t == nil:
		case removed != 0:
			t.removed = append(t.removed, a)
		default:
			t.Assignees = append(t.Assignees, a)
		}
	}
	return rows.Err()
}

func (v *V1) task(ctx context.Context, q querier, workspaceID, id string) (*taskRow, error) {
	t, err := scanTask(q.QueryRowContext(ctx, `SELECT `+taskCols+` FROM v1_tasks WHERE workspace_id = ? AND id = ?`, workspaceID, id))
	if err != nil {
		return nil, err
	}
	return t, v.taskMembers(ctx, q, map[string]*taskRow{t.ID: t}, `t.workspace_id = ? AND t.id = ?`, workspaceID, id)
}

// editsTask reports whether member may change a task by gave (protocol 14.2).
func editsTask(acc perm.Workspace, member, by string) bool {
	if member == acc.Leader {
		return true
	}
	return isMember(acc, member) && acc.Has(member, perm.AssignTasks) && (member == by || acc.Rank(member) > acc.Rank(by))
}

func givenTo(as []v1.TaskAssignee, member string) bool {
	for _, a := range as {
		if a.Member == member {
			return true
		}
	}
	return false
}

func seesTask(acc perm.Workspace, member string, t *taskRow) bool {
	return isMember(acc, member) && (member == t.By || givenTo(t.Assignees, member) || editsTask(acc, member, t.By))
}

// seesRef reports whether member sees the feature ref names. A deleted one
// stays as visible as it was: where it is was told with the task.
func (v *V1) seesRef(ctx context.Context, q querier, workspaceID string, acc perm.Workspace, member string, ref *v1.MessageRef) (bool, error) {
	if ref == nil {
		return true, nil
	}
	owner, err := v.refOwner(ctx, q, workspaceID, ref)
	if errors.Is(err, v1.ErrUnknownRow) {
		return false, nil
	}
	return err == nil && acc.CanSeeRow(member, ref.Layer, owner), err
}

// refOwner is who made the row ref names, on the layer it names.
func (v *V1) refOwner(ctx context.Context, q querier, workspaceID string, ref *v1.MessageRef) (string, error) {
	var owner string
	err := q.QueryRowContext(ctx, `SELECT owner FROM v1_rows WHERE workspace_id = ? AND id = ? AND layer_id = ?`, workspaceID, ref.Row, ref.Layer).Scan(&owner)
	if errors.Is(err, sql.ErrNoRows) {
		return "", v1.ErrUnknownRow
	}
	return owner, err
}

// taskFor is t as reader sees it (protocol 14.1): others' notes and files for
// its giver and those who may change it, a feature hidden from who cannot see it.
func (v *V1) taskFor(ctx context.Context, q querier, workspaceID string, acc perm.Workspace, reader string, t *taskRow) (v1.Task, error) {
	out := t.Task
	out.CanEdit = editsTask(acc, reader, t.By)
	out.Assignees = make([]v1.TaskAssignee, len(t.Assignees))
	copy(out.Assignees, t.Assignees)
	for i := range out.Assignees {
		if a := &out.Assignees[i]; a.Member != reader && reader != t.By && !out.CanEdit {
			a.Note, a.Files = "", nil
		}
	}
	ok, err := v.seesRef(ctx, q, workspaceID, acc, reader, t.Ref)
	if err != nil {
		return out, err
	}
	if !ok {
		out.Ref, out.Geometry = &v1.MessageRef{Kind: "feature", Hidden: true}, nil
	}
	return out, nil
}

// checkPlace checks where a task is (protocol 14.2): a geometry in degrees,
// or a feature; the feature there, and seen by actor and all of members.
func (v *V1) checkPlace(ctx context.Context, tx *Tx, workspaceID string, acc perm.Workspace, actor string, p v1.TaskPlace, members []string) error {
	if p.Ref == nil {
		return nil
	}
	owner, err := v.refOwner(ctx, tx, workspaceID, p.Ref)
	if err != nil {
		return err
	}
	if !acc.CanSeeRow(actor, p.Ref.Layer, owner) {
		return v1.ErrUnknownRow
	}
	var blind []string
	for _, m := range members {
		if isMember(acc, m) && !acc.CanSeeRow(m, p.Ref.Layer, owner) {
			blind = append(blind, m)
		}
	}
	if len(blind) > 0 {
		return v1.CannotSeeError{Members: blind}
	}
	return nil
}

func cleanTaskText(s string) (string, error) {
	s = strings.TrimSpace(s)
	if s == "" || utf8.RuneCountInString(s) > v1.MaxTaskText {
		return "", store.ErrInvalid
	}
	return s, nil
}

// cleanPlace checks the shape of a place: null is no geometry.
func cleanPlace(p v1.TaskPlace) (v1.TaskPlace, error) {
	if string(p.Geometry) == "null" {
		p.Geometry = nil
	}
	if p.Ref != nil {
		if p.Ref.Kind != "feature" || p.Ref.Layer == "" || p.Ref.Row == "" {
			return p, store.ErrInvalid
		}
		p.Ref = &v1.MessageRef{Kind: "feature", Layer: p.Ref.Layer, Row: p.Ref.Row}
	}
	if len(p.Geometry) == 0 {
		if p.Ref == nil {
			return p, store.ErrInvalid
		}
		return p, nil
	}
	var g struct {
		Type        string `json:"type"`
		Coordinates any    `json:"coordinates"`
	}
	if len(p.Geometry) > maxValue || json.Unmarshal(p.Geometry, &g) != nil || !validGeometry(g.Type, p.Geometry) || !inDegrees(g.Coordinates) {
		return p, store.ErrInvalid
	}
	return p, nil
}

// inDegrees reports whether every position of nested GeoJSON coordinates is
// a longitude and a latitude.
func inDegrees(c any) bool {
	list, ok := c.([]any)
	if !ok || len(list) == 0 {
		return false
	}
	if lon, ok := list[0].(float64); ok {
		lat, ok := list[1].(float64) // validGeometry saw two numbers at least
		return ok && lon >= -180 && lon <= 180 && lat >= -90 && lat <= 90
	}
	for _, x := range list {
		if !inDegrees(x) {
			return false
		}
	}
	return true
}

// cleanAssignees drops repeats; each must be a member, or already on the task.
func cleanAssignees(acc perm.Workspace, ids []string, already []v1.TaskAssignee) ([]string, error) {
	var out []string
	seen := map[string]bool{}
	for _, id := range ids {
		if !isMember(acc, id) && !givenTo(already, id) {
			return nil, store.ErrInvalid
		}
		if !seen[id] {
			seen[id] = true
			out = append(out, id)
		}
	}
	if len(out) == 0 || len(out) > v1.MaxTaskAssignees {
		return nil, store.ErrInvalid
	}
	return out, nil
}

func (v *V1) nextTaskSeq(ctx context.Context, tx *Tx, workspaceID string) (int64, error) {
	var seq int64
	err := tx.QueryRowContext(ctx, `UPDATE v1_workspaces SET last_task_seq = last_task_seq + 1 WHERE id = ? RETURNING last_task_seq`, workspaceID).Scan(&seq)
	return seq, err
}

func taskJSON(t v1.Task) (string, error) {
	b, err := json.Marshal(taskBody{Text: t.Text, Due: t.Due, Geometry: t.Geometry, Ref: t.Ref})
	return string(b), err
}

func fmtOptTime(t *time.Time) string {
	if t == nil {
		return ""
	}
	return fmtV1Time(*t)
}

func (v *V1) CreateTask(ctx context.Context, workspaceID, actor string, in v1.TaskInput) (v1.Task, bool, error) {
	place, err := cleanPlace(v1.TaskPlace{Geometry: in.Geometry, Ref: in.Ref})
	if err != nil {
		return v1.Task{}, false, err
	}
	text, err := cleanTaskText(in.Text)
	if err != nil || !fieldPattern.MatchString(in.ID) {
		return v1.Task{}, false, store.ErrInvalid
	}
	tx, ws, acc, err := v.begin(ctx, workspaceID)
	if err != nil {
		return v1.Task{}, false, err
	}
	defer tx.Rollback()
	if old, err := v.task(ctx, tx, ws.ID, in.ID); err == nil {
		if old.By != actor {
			return v1.Task{}, false, store.ErrConflict
		}
		t, err := v.taskFor(ctx, tx, ws.ID, acc, actor, old)
		return t, false, err
	} else if !errors.Is(err, store.ErrNotFound) {
		return v1.Task{}, false, err
	}
	if !isMember(acc, actor) || !acc.Has(actor, perm.AssignTasks) {
		return v1.Task{}, false, store.ErrForbidden
	}
	if ws.ArchivedAt != nil {
		return v1.Task{}, false, store.ErrArchived
	}
	members, err := cleanAssignees(acc, in.Assignees, nil)
	if err != nil {
		return v1.Task{}, false, err
	}
	if err := v.checkPlace(ctx, tx, ws.ID, acc, actor, place, members); err != nil {
		return v1.Task{}, false, err
	}
	seq, err := v.nextTaskSeq(ctx, tx, ws.ID)
	if err != nil {
		return v1.Task{}, false, err
	}
	t := &taskRow{Task: v1.Task{ID: in.ID, Seq: seq, Version: 1, By: actor, At: v.clock(), Text: text, Due: in.Due, Geometry: place.Geometry, Ref: place.Ref}}
	body, err := taskJSON(t.Task)
	if err != nil {
		return v1.Task{}, false, err
	}
	if _, err := tx.ExecContext(ctx, `INSERT INTO v1_tasks (workspace_id, `+taskCols+`) VALUES (?,?,?,?,?,?,'','',?)`,
		ws.ID, t.ID, t.Seq, t.Version, t.By, fmtV1Time(t.At), body); err != nil {
		return v1.Task{}, false, err
	}
	if err := v.setAssignees(ctx, tx, ws.ID, t, members); err != nil {
		return v1.Task{}, false, err
	}
	out, err := v.taskFor(ctx, tx, ws.ID, acc, actor, t)
	if err != nil {
		return v1.Task{}, false, err
	}
	return out, true, tx.Commit()
}

// setAssignees makes members the ones t is given to, in this order. Those
// taken off keep their report for when they are given it again.
func (v *V1) setAssignees(ctx context.Context, tx *Tx, workspaceID string, t *taskRow, members []string) error {
	known := map[string]v1.TaskAssignee{}
	for _, a := range append(append([]v1.TaskAssignee{}, t.Assignees...), t.removed...) {
		known[a.Member] = a
	}
	if _, err := tx.ExecContext(ctx, `UPDATE v1_task_members SET removed = 1 WHERE workspace_id = ? AND task_id = ?`, workspaceID, t.ID); err != nil {
		return err
	}
	t.Assignees, t.removed = nil, nil
	for i, m := range members {
		a, ok := known[m]
		if !ok {
			a = v1.TaskAssignee{Member: m, State: v1.TaskSent}
		}
		delete(known, m)
		t.Assignees = append(t.Assignees, a)
		if _, err := tx.ExecContext(ctx, `INSERT INTO v1_task_members (workspace_id, task_id, member_id, position, state) VALUES (?,?,?,?,?)
			ON CONFLICT (workspace_id, task_id, member_id) DO UPDATE SET position = excluded.position, removed = 0`, workspaceID, t.ID, m, i, v1.TaskSent); err != nil {
			return err
		}
	}
	for _, a := range known {
		t.removed = append(t.removed, a)
	}
	return nil
}

func sameTime(a, b *time.Time) bool {
	return a == nil && b == nil || a != nil && b != nil && a.Equal(*b)
}

func (v *V1) UpdateTask(ctx context.Context, workspaceID, actor, id string, u v1.TaskUpdate, baseVersion int64) (v1.Task, error) {
	tx, ws, acc, err := v.begin(ctx, workspaceID)
	if err != nil {
		return v1.Task{}, err
	}
	defer tx.Rollback()
	t, err := v.task(ctx, tx, ws.ID, id)
	if err != nil {
		return v1.Task{}, err
	}
	if !seesTask(acc, actor, t) {
		return v1.Task{}, store.ErrNotFound
	}
	if !editsTask(acc, actor, t.By) {
		return v1.Task{}, store.ErrForbidden
	}
	if ws.ArchivedAt != nil {
		return v1.Task{}, store.ErrArchived
	}
	if t.Version != baseVersion {
		now, err := v.taskFor(ctx, tx, ws.ID, acc, actor, t)
		if err != nil {
			return v1.Task{}, err
		}
		return v1.Task{}, v1.StaleTaskError{Task: now}
	}
	anew := false // what they saw is no longer what the task says
	if u.Text != nil {
		text, err := cleanTaskText(*u.Text)
		if err != nil {
			return v1.Task{}, err
		}
		anew = anew || text != t.Text
		t.Text = text
	}
	if u.SetDue {
		anew = anew || !sameTime(t.Due, u.Due)
		t.Due = u.Due
	}
	if u.Place != nil {
		place, err := cleanPlace(*u.Place)
		if err != nil {
			return v1.Task{}, err
		}
		anew = anew || string(place.Geometry) != string(t.Geometry)
		t.Geometry, t.Ref = place.Geometry, place.Ref
	}
	var members []string
	for _, a := range t.Assignees {
		members = append(members, a.Member)
	}
	if u.Assignees != nil {
		if members, err = cleanAssignees(acc, u.Assignees, t.Assignees); err != nil {
			return v1.Task{}, err
		}
	}
	if u.Place != nil || u.Assignees != nil {
		if err := v.checkPlace(ctx, tx, ws.ID, acc, actor, v1.TaskPlace{Geometry: t.Geometry, Ref: t.Ref}, members); err != nil {
			return v1.Task{}, err
		}
	}
	now := v.clock()
	if u.Cancelled != nil {
		switch {
		case !*u.Cancelled:
			t.CancelledAt = nil
		case t.CancelledAt == nil:
			t.CancelledAt = &now
		}
	}
	if u.Assignees != nil {
		if err := v.setAssignees(ctx, tx, ws.ID, t, members); err != nil {
			return v1.Task{}, err
		}
	}
	if anew {
		if _, err := tx.ExecContext(ctx, `UPDATE v1_task_members SET state = ? WHERE workspace_id = ? AND task_id = ? AND state = ?`, v1.TaskSent, ws.ID, t.ID, v1.TaskSeen); err != nil {
			return v1.Task{}, err
		}
		for i := range t.Assignees {
			if t.Assignees[i].State == v1.TaskSeen {
				t.Assignees[i].State = v1.TaskSent
			}
		}
	}
	t.Version++
	t.EditedAt = &now
	if t.Seq, err = v.nextTaskSeq(ctx, tx, ws.ID); err != nil {
		return v1.Task{}, err
	}
	body, err := taskJSON(t.Task)
	if err != nil {
		return v1.Task{}, err
	}
	if _, err := tx.ExecContext(ctx, `UPDATE v1_tasks SET seq = ?, version = ?, edited_at = ?, cancelled_at = ?, body = ? WHERE workspace_id = ? AND id = ?`,
		t.Seq, t.Version, fmtV1Time(now), fmtOptTime(t.CancelledAt), body, ws.ID, t.ID); err != nil {
		return v1.Task{}, err
	}
	out, err := v.taskFor(ctx, tx, ws.ID, acc, actor, t)
	if err != nil {
		return v1.Task{}, err
	}
	return out, tx.Commit()
}

func (v *V1) ReportTask(ctx context.Context, workspaceID, actor, id string, r v1.TaskReport) (v1.Task, error) {
	seen := r.State == v1.TaskSeen
	if !seen && r.State != v1.TaskDoing && r.State != v1.TaskDone ||
		utf8.RuneCountInString(r.Note) > v1.MaxTaskText || len(r.Files) > v1.MaxMessageFiles || seen && (r.Note != "" || len(r.Files) > 0) {
		return v1.Task{}, store.ErrInvalid
	}
	tx, ws, acc, err := v.begin(ctx, workspaceID)
	if err != nil {
		return v1.Task{}, err
	}
	defer tx.Rollback()
	t, err := v.task(ctx, tx, ws.ID, id)
	if err != nil {
		return v1.Task{}, err
	}
	var mine *v1.TaskAssignee
	for i := range t.Assignees {
		if t.Assignees[i].Member == actor {
			mine = &t.Assignees[i]
		}
	}
	if mine == nil || !isMember(acc, actor) {
		return v1.Task{}, store.ErrNotFound
	}
	if ws.ArchivedAt != nil {
		return v1.Task{}, store.ErrArchived
	}
	// By the server's clock, as edit times are (protocol 6.3).
	now := v.clock()
	at := now
	if !r.At.IsZero() {
		at = r.At.UTC()
		if !r.ClientNow.IsZero() {
			at = now.Add(-r.ClientNow.Sub(r.At))
		}
		if at.After(now) {
			at = now
		}
	}
	reported := mine.State == v1.TaskDoing || mine.State == v1.TaskDone
	if seen && mine.State != v1.TaskSent || !seen && reported && mine.At != nil && at.Before(mine.At.Add(-reportSlack)) {
		return v.taskFor(ctx, tx, ws.ID, acc, actor, t)
	}
	if err := v.checkFiles(ctx, tx, ws.ID, acc, actor, r.Files); err != nil {
		return v1.Task{}, err
	}
	if !seen && reported && mine.At != nil && at.Before(*mine.At) {
		at = *mine.At
	}
	mine.State, mine.At = r.State, &at
	if !seen { // seeing it again keeps what was said before the task changed
		mine.Note, mine.Files = strings.TrimSpace(r.Note), r.Files
	}
	body, err := json.Marshal(reportBody{Note: mine.Note, Files: mine.Files})
	if err != nil {
		return v1.Task{}, err
	}
	if _, err := tx.ExecContext(ctx, `UPDATE v1_task_members SET state = ?, at = ?, body = ? WHERE workspace_id = ? AND task_id = ? AND member_id = ?`,
		mine.State, fmtV1Time(at), string(body), ws.ID, t.ID, actor); err != nil {
		return v1.Task{}, err
	}
	if t.Seq, err = v.nextTaskSeq(ctx, tx, ws.ID); err != nil {
		return v1.Task{}, err
	}
	if _, err := tx.ExecContext(ctx, `UPDATE v1_tasks SET seq = ? WHERE workspace_id = ? AND id = ?`, t.Seq, ws.ID, t.ID); err != nil {
		return v1.Task{}, err
	}
	out, err := v.taskFor(ctx, tx, ws.ID, acc, actor, t)
	if err != nil {
		return v1.Task{}, err
	}
	return out, tx.Commit()
}

func (v *V1) Task(ctx context.Context, workspaceID, actor, id string) (v1.Task, error) {
	acc, err := v.Access(ctx, workspaceID)
	if err != nil {
		return v1.Task{}, err
	}
	t, err := v.task(ctx, v.d.db, workspaceID, id)
	if err != nil {
		return v1.Task{}, err
	}
	if !seesTask(acc, actor, t) {
		return v1.Task{}, store.ErrNotFound
	}
	return v.taskFor(ctx, v.d.db, workspaceID, acc, actor, t)
}

func (v *V1) Tasks(ctx context.Context, workspaceID, actor string, after int64, limit int) (v1.TaskPage, error) {
	if limit <= 0 {
		limit = v1.DefaultTasksPage
	}
	limit = min(limit, v1.MaxTasksPage)
	page := v1.TaskPage{Tasks: []v1.Task{}, Gone: []string{}, Seq: after}
	// One transaction: a report between the two reads would leave a task without the state its seq stands for.
	tx, _, acc, err := v.begin(ctx, workspaceID)
	if err != nil {
		return page, err
	}
	defer tx.Rollback()
	if !isMember(acc, actor) {
		return page, store.ErrForbidden
	}
	rows, err := tx.QueryContext(ctx, `SELECT `+taskCols+` FROM v1_tasks WHERE workspace_id = ? AND seq > ? ORDER BY seq LIMIT ?`, workspaceID, after, limit+1)
	if err != nil {
		return page, err
	}
	var all []*taskRow
	for rows.Next() {
		t, err := scanTask(rows)
		if err != nil {
			rows.Close()
			return page, err
		}
		all = append(all, t)
	}
	rows.Close()
	if err := rows.Err(); err != nil {
		return page, err
	}
	if page.More = len(all) > limit; page.More {
		all = all[:limit]
	}
	if len(all) == 0 {
		return page, nil
	}
	page.Seq = all[len(all)-1].Seq
	byID := make(map[string]*taskRow, len(all))
	for _, t := range all {
		byID[t.ID] = t
	}
	if err := v.taskMembers(ctx, tx, byID, `t.workspace_id = ? AND t.seq > ? AND t.seq <= ?`, workspaceID, after, page.Seq); err != nil {
		return page, err
	}
	for _, t := range all {
		if seesTask(acc, actor, t) {
			seen, err := v.taskFor(ctx, tx, workspaceID, acc, actor, t)
			if err != nil {
				return page, err
			}
			page.Tasks = append(page.Tasks, seen)
		} else if givenTo(t.removed, actor) {
			page.Gone = append(page.Gone, t.ID)
		}
	}
	return page, nil
}

func (v *V1) TaskAudience(ctx context.Context, workspaceID, id string) ([]string, error) {
	acc, err := v.Access(ctx, workspaceID)
	if err != nil {
		return nil, err
	}
	t, err := v.task(ctx, v.d.db, workspaceID, id)
	if err != nil {
		return nil, err
	}
	out := []string{}
	for m := range acc.Members {
		if seesTask(acc, m, t) || givenTo(t.removed, m) {
			out = append(out, m)
		}
	}
	if _, ok := acc.Members[acc.Leader]; !ok {
		out = append(out, acc.Leader)
	}
	sort.Strings(out)
	return out, nil
}

// hasTask reports whether a task not cancelled is given to member (protocol 9.2).
func (v *V1) hasTask(ctx context.Context, q querier, workspaceID, member string) (bool, error) {
	var n int
	err := q.QueryRowContext(ctx, `SELECT COUNT(*) FROM v1_task_members m JOIN v1_tasks t ON t.workspace_id = m.workspace_id AND t.id = m.task_id
		WHERE m.workspace_id = ? AND m.member_id = ? AND m.removed = 0 AND t.cancelled_at = ''`, workspaceID, member).Scan(&n)
	return n > 0, err
}

// taskFileVisible reports whether a report actor sees carries file sha (protocol 14.3).
func (v *V1) taskFileVisible(ctx context.Context, q querier, workspaceID string, acc perm.Workspace, actor, sha string) (bool, error) {
	ids, err := strings2(ctx, q, `SELECT task_id FROM v1_task_members WHERE workspace_id = ? AND removed = 0 AND body LIKE ?`, workspaceID, "%"+sha+"%")
	if err != nil {
		return false, err
	}
	for _, id := range ids {
		t, err := v.task(ctx, q, workspaceID, id)
		if err != nil {
			return false, err
		}
		if !seesTask(acc, actor, t) {
			continue
		}
		for _, a := range t.Assignees {
			if a.Member != actor && actor != t.By && !editsTask(acc, actor, t.By) {
				continue
			}
			for _, f := range a.Files {
				if f.SHA256 == sha || f.Thumb == sha {
					return true, nil
				}
			}
		}
	}
	return false, nil
}
