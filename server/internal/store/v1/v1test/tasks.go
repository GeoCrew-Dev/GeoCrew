package v1test

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"reflect"
	"strings"
	"testing"
	"time"

	"github.com/GeoCrew-Dev/GeoCrew/server/internal/merge"
	"github.com/GeoCrew-Dev/GeoCrew/server/internal/perm"
	"github.com/GeoCrew-Dev/GeoCrew/server/internal/store"
	v1 "github.com/GeoCrew-Dev/GeoCrew/server/internal/store/v1"
)

// Tasks (protocol 14): giving, changing, reporting, who sees what, and paging.

var spot = json.RawMessage(`{"type":"Point","coordinates":[116.391,39.907]}`)

// states is each assignee's state, in the order given.
func states(t v1.Task) string {
	var out []string
	for _, a := range t.Assignees {
		out = append(out, a.State)
	}
	return strings.Join(out, ",")
}

func tasks(t *testing.T, open Opener) {
	ctx := context.Background()
	c := newClock()
	tm := newTeam(t, open(t, c.Now))
	s, ws, l, a, b := tm.s, tm.ws, tm.lead.Member.ID, tm.a.Member.ID, tm.b.Member.ID
	due := time.Date(2026, 11, 27, 9, 0, 0, 0, time.UTC)

	in := v1.TaskInput{ID: uuid(1), Text: " 追到沟口 ", Due: &due, Geometry: spot, Assignees: []string{a, a, b}}
	got, created, err := s.CreateTask(ctx, ws, l, in)
	if err != nil || !created || got.Version != 1 || got.Seq != 1 || got.Text != "追到沟口" || got.By != l || !got.Due.Equal(due) || !got.CanEdit || states(got) != "sent,sent" {
		t.Fatalf("give: %v %v %+v", err, created, got)
	}
	if again, created, err := s.CreateTask(ctx, ws, l, in); err != nil || created || again.Seq != 1 {
		t.Fatalf("the same id again: %v %v %+v", err, created, again)
	}
	if _, _, err := s.CreateTask(ctx, ws, a, in); !errors.Is(err, store.ErrConflict) {
		t.Fatalf("another's id: %v", err)
	}
	for name, bad := range map[string]v1.TaskInput{
		"no text":            {ID: uuid(9), Text: "  ", Geometry: spot, Assignees: []string{a}},
		"too long":           {ID: uuid(9), Text: strings.Repeat("长", v1.MaxTaskText+1), Geometry: spot, Assignees: []string{a}},
		"no one":             {ID: uuid(9), Text: "x", Geometry: spot},
		"a stranger":         {ID: uuid(9), Text: "x", Geometry: spot, Assignees: []string{a, "nobody"}},
		"nowhere":            {ID: uuid(9), Text: "x", Assignees: []string{a}},
		"null is nowhere":    {ID: uuid(9), Text: "x", Geometry: json.RawMessage(`null`), Assignees: []string{a}},
		"metres, no degrees": {ID: uuid(9), Text: "x", Geometry: json.RawMessage(`{"type":"Point","coordinates":[448000,4419000]}`), Assignees: []string{a}},
		"one far vertex": {ID: uuid(9), Text: "x", Assignees: []string{a},
			Geometry: json.RawMessage(`{"type":"MultiPolygon","coordinates":[[[[1,1],[2,1],[2,2],[1,1]]],[[[1,1],[2,1],[2,91],[1,1]]]]}`)},
		"not a geometry": {ID: uuid(9), Text: "x", Geometry: json.RawMessage(`{"type":"Point","coordinates":[]}`), Assignees: []string{a}},
		"a collection":   {ID: uuid(9), Text: "x", Geometry: json.RawMessage(`{"type":"GeometryCollection","geometries":[]}`), Assignees: []string{a}},
	} {
		if _, _, err := s.CreateTask(ctx, ws, l, bad); !errors.Is(err, store.ErrInvalid) {
			t.Errorf("%s: %v", name, err)
		}
	}
	// A polygon with a hole in two parts, and a line, are places too.
	for i, g := range []string{
		`{"type":"MultiPolygon","coordinates":[[[[1,1],[5,1],[5,5],[1,1]],[[2,2],[3,2],[3,3],[2,2]]],[[[7,7],[8,7],[8,8],[7,7]]]]}`,
		`{"type":"LineString","coordinates":[[116.1,39.1,50],[116.2,39.4,51],[116.1,39.5,52]]}`,
	} {
		if _, _, err := s.CreateTask(ctx, ws, l, v1.TaskInput{ID: uuid(20 + i), Text: "x", Geometry: json.RawMessage(g), Assignees: []string{l}}); err != nil {
			t.Errorf("%s: %v", g, err)
		}
	}

	// b sees it, being given it; what a member gave a, b does not.
	if got, err := s.Task(ctx, ws, b, uuid(1)); err != nil || got.CanEdit || states(got) != "sent,sent" {
		t.Fatalf("b's view: %v %+v", err, got)
	}
	if _, _, err := s.CreateTask(ctx, ws, a, v1.TaskInput{ID: uuid(2), Text: "自己去", Geometry: spot, Assignees: []string{a}}); err != nil {
		t.Fatal(err)
	}
	if _, err := s.Task(ctx, ws, b, uuid(2)); !errors.Is(err, store.ErrNotFound) {
		t.Fatalf("b sees a's task: %v", err)
	}
	if _, err := s.UpdateTask(ctx, ws, b, uuid(2), v1.TaskUpdate{}, 1); !errors.Is(err, store.ErrNotFound) {
		t.Fatalf("b changes a's task: %v", err)
	}
	if got, err := s.Task(ctx, ws, l, uuid(2)); err != nil || !got.CanEdit {
		t.Fatalf("the leader's view: %v %+v", err, got)
	}

	// Changing it: who may, from which version, and what the seen see again.
	if _, err := s.UpdateTask(ctx, ws, a, uuid(1), v1.TaskUpdate{}, 1); !errors.Is(err, store.ErrForbidden) {
		t.Fatalf("a changes the leader's task: %v", err)
	}
	if _, err := s.ReportTask(ctx, ws, a, uuid(1), v1.TaskReport{State: v1.TaskSeen}); err != nil {
		t.Fatal(err)
	}
	if _, err := s.ReportTask(ctx, ws, b, uuid(1), v1.TaskReport{State: v1.TaskDoing}); err != nil {
		t.Fatal(err)
	}
	text := "追到桥边"
	got, err = s.UpdateTask(ctx, ws, l, uuid(1), v1.TaskUpdate{Text: &text, SetDue: true}, 1)
	if err != nil || got.Text != text || got.Due != nil || got.Version != 2 || got.EditedAt == nil || states(got) != "sent,doing" {
		t.Fatalf("change: %v %+v", err, got)
	}
	var stale v1.StaleTaskError
	if _, err := s.UpdateTask(ctx, ws, l, uuid(1), v1.TaskUpdate{Text: &text}, 1); !errors.As(err, &stale) || stale.Task.Text != text || stale.Task.Version != 2 {
		t.Fatalf("stale: %v", err)
	}
	if _, err := s.ReportTask(ctx, ws, a, uuid(1), v1.TaskReport{State: v1.TaskSeen}); err != nil {
		t.Fatal(err)
	}
	yes, no := true, false
	got, err = s.UpdateTask(ctx, ws, l, uuid(1), v1.TaskUpdate{Cancelled: &yes}, 2)
	if err != nil || got.CancelledAt == nil || states(got) != "seen,doing" {
		t.Fatalf("cancel: %v %+v", err, got)
	}
	// Done without a signal, sent after the cancelling: the leader hears of it all the same.
	if got, err := s.ReportTask(ctx, ws, b, uuid(1), v1.TaskReport{State: v1.TaskDone, Note: "早做完了"}); err != nil || states(got) != "seen,done" || got.CancelledAt == nil {
		t.Fatalf("done after cancelling: %v %+v", err, got)
	}
	if got, err := s.UpdateTask(ctx, ws, l, uuid(1), v1.TaskUpdate{Cancelled: &no}, 3); err != nil || got.CancelledAt != nil {
		t.Fatalf("back: %v %+v", err, got)
	}

	// Taken off it, b loses sight of it but not the report; given it again, it is there.
	if _, err := s.UpdateTask(ctx, ws, l, uuid(1), v1.TaskUpdate{Assignees: []string{}}, 4); !errors.Is(err, store.ErrInvalid) {
		t.Fatalf("no one left: %v", err)
	}
	if got, err := s.UpdateTask(ctx, ws, l, uuid(1), v1.TaskUpdate{Assignees: []string{a}}, 4); err != nil || states(got) != "seen" {
		t.Fatalf("off: %v %+v", err, got)
	}
	if _, err := s.Task(ctx, ws, b, uuid(1)); !errors.Is(err, store.ErrNotFound) {
		t.Fatalf("b still sees it: %v", err)
	}
	if _, err := s.ReportTask(ctx, ws, b, uuid(1), v1.TaskReport{State: v1.TaskDone}); !errors.Is(err, store.ErrNotFound) {
		t.Fatalf("b still reports: %v", err)
	}
	if who, err := s.TaskAudience(ctx, ws, uuid(1)); err != nil || len(who) != 3 {
		t.Fatalf("b is told it is gone: %v %v", err, who)
	}
	if got, err := s.UpdateTask(ctx, ws, l, uuid(1), v1.TaskUpdate{Assignees: []string{b, a}}, 5); err != nil || states(got) != "done,seen" || got.Assignees[0].Note != "早做完了" {
		t.Fatalf("on again: %v %+v", err, got)
	}

	// Someone who left stays on the list; the task can still be changed around them.
	if err := s.RemoveMember(ctx, ws, b, b); err != nil {
		t.Fatal(err)
	}
	if got, err := s.UpdateTask(ctx, ws, l, uuid(1), v1.TaskUpdate{Assignees: []string{a, b, l}}, 6); err != nil || states(got) != "seen,done,sent" {
		t.Fatalf("with one who left: %v %+v", err, got)
	}
	if _, _, err := s.CreateTask(ctx, ws, l, v1.TaskInput{ID: uuid(3), Text: "x", Geometry: spot, Assignees: []string{b}}); !errors.Is(err, store.ErrInvalid) {
		t.Fatalf("give one who left: %v", err)
	}

	// Without assign_tasks: neither giving nor changing, still seeing what one gave.
	perms := copyLevels(v1.DefaultBasePermissions)
	delete(perms, perm.AssignTasks)
	rs, err := s.Roles(ctx, ws)
	if err != nil {
		t.Fatal(err)
	}
	if _, err := s.UpdateRole(ctx, ws, l, perm.Base, v1.RoleUpdate{Permissions: perms}, rs[len(rs)-1].Version); err != nil {
		t.Fatal(err)
	}
	if _, _, err := s.CreateTask(ctx, ws, a, v1.TaskInput{ID: uuid(4), Text: "x", Geometry: spot, Assignees: []string{a}}); !errors.Is(err, store.ErrForbidden) {
		t.Fatalf("give without the permission: %v", err)
	}
	if got, err := s.Task(ctx, ws, a, uuid(2)); err != nil || got.CanEdit {
		t.Fatalf("one's own without the permission: %v %+v", err, got)
	}
	// One above the giver, with the permission, may change what they gave.
	deputy, err := s.Join(ctx, tm.lead.Workspace.InviteCode, "d", "d phone")
	if err != nil {
		t.Fatal(err)
	}
	role, err := s.CreateRole(ctx, ws, l, "副组长", 10, map[string]perm.Level{perm.AssignTasks: perm.All}, nil)
	if err != nil {
		t.Fatal(err)
	}
	if _, err := s.SetMemberRoles(ctx, ws, l, deputy.Member.ID, []string{role.ID}); err != nil {
		t.Fatal(err)
	}
	if got, err := s.UpdateTask(ctx, ws, deputy.Member.ID, uuid(2), v1.TaskUpdate{Cancelled: &yes}, 1); err != nil || got.CancelledAt == nil {
		t.Fatalf("the deputy cancels a's: %v", err)
	}
	if _, err := s.Task(ctx, ws, deputy.Member.ID, uuid(1)); !errors.Is(err, store.ErrNotFound) {
		t.Fatalf("the deputy sees the leader's: %v", err)
	}

	// Archived: read, not written.
	if _, err := s.UpdateWorkspace(ctx, ws, l, v1.WorkspaceUpdate{Archived: &yes}); err != nil {
		t.Fatal(err)
	}
	if _, _, err := s.CreateTask(ctx, ws, l, v1.TaskInput{ID: uuid(5), Text: "x", Geometry: spot, Assignees: []string{a}}); !errors.Is(err, store.ErrArchived) {
		t.Fatalf("give while archived: %v", err)
	}
	if _, err := s.ReportTask(ctx, ws, a, uuid(1), v1.TaskReport{State: v1.TaskDone}); !errors.Is(err, store.ErrArchived) {
		t.Fatalf("report while archived: %v", err)
	}
	if page, err := s.Tasks(ctx, ws, a, 0, 0); err != nil || len(page.Tasks) != 2 {
		t.Fatalf("read while archived: %v %+v", err, page)
	}
}

func taskReports(t *testing.T, open Opener) {
	ctx := context.Background()
	c := newClock()
	tm := newTeam(t, open(t, c.Now))
	s, ws, l, a, b := tm.s, tm.ws, tm.lead.Member.ID, tm.a.Member.ID, tm.b.Member.ID
	if _, _, err := s.CreateTask(ctx, ws, l, v1.TaskInput{ID: uuid(1), Text: "x", Geometry: spot, Assignees: []string{a, b}}); err != nil {
		t.Fatal(err)
	}
	photo := v1.MessageFile{SHA256: voiceSHA, Type: "audio/mp4", Size: 3, Name: "1.m4a"}
	for name, bad := range map[string]v1.TaskReport{
		"no state":        {},
		"sent":            {State: v1.TaskSent},
		"a note on seen":  {State: v1.TaskSeen, Note: "x"},
		"files on seen":   {State: v1.TaskSeen, Files: []v1.MessageFile{photo}},
		"too many files":  {State: v1.TaskDone, Files: make([]v1.MessageFile, v1.MaxMessageFiles+1)},
		"a note too long": {State: v1.TaskDone, Note: strings.Repeat("长", v1.MaxTaskText+1)},
	} {
		if _, err := s.ReportTask(ctx, ws, a, uuid(1), bad); !errors.Is(err, store.ErrInvalid) {
			t.Errorf("%s: %v", name, err)
		}
	}
	if _, err := s.ReportTask(ctx, ws, l, uuid(1), v1.TaskReport{State: v1.TaskDone}); !errors.Is(err, store.ErrNotFound) {
		t.Fatalf("one it was not given to: %v", err)
	}

	// Done two hours ago by a phone a day slow, sent now: the time is moved onto the server's clock.
	now := c.Now()
	phone := now.Add(-24 * time.Hour)
	report := v1.TaskReport{State: v1.TaskDone, Note: "追到桥边", At: phone.Add(-2 * time.Hour), ClientNow: phone}
	got, err := s.ReportTask(ctx, ws, a, uuid(1), report)
	if err != nil || states(got) != "done,sent" {
		t.Fatalf("done: %v %+v", err, got)
	}
	if at := got.Assignees[0].At; at.Sub(now.Add(-2*time.Hour)).Abs() > 10*time.Second {
		t.Fatalf("at %v, two hours before %v", at, now)
	}
	// Then the same moment with the files, a little earlier by the server's clock: still taken.
	missing := report
	missing.Files = []v1.MessageFile{photo}
	var notUp v1.NotUploadedError
	if _, err := s.ReportTask(ctx, ws, a, uuid(1), missing); !errors.As(err, &notUp) || notUp.SHA256 != voiceSHA {
		t.Fatalf("files not up: %v", err)
	}
	uploaded(t, s, ws, a, voiceSHA)
	withFiles := missing
	withFiles.ClientNow = phone.Add(20 * time.Second)
	got, err = s.ReportTask(ctx, ws, a, uuid(1), withFiles)
	if err != nil || len(got.Assignees[0].Files) != 1 || got.Assignees[0].Note != "追到桥边" {
		t.Fatalf("with files: %v %+v", err, got)
	}
	// One from before is late: nothing changes, not even the seq.
	late := v1.TaskReport{State: v1.TaskDoing, At: phone.Add(-3 * time.Hour), ClientNow: phone}
	if again, err := s.ReportTask(ctx, ws, a, uuid(1), late); err != nil || states(again) != "done,sent" || again.Seq != got.Seq {
		t.Fatalf("a late one: %v %+v", err, again)
	}
	if again, err := s.ReportTask(ctx, ws, a, uuid(1), v1.TaskReport{State: v1.TaskSeen}); err != nil || states(again) != "done,sent" {
		t.Fatalf("seen after done: %v %+v", err, again)
	}
	// Seen now, done an hour ago without a signal: done counts, seen is no report of the work.
	if _, err := s.ReportTask(ctx, ws, b, uuid(1), v1.TaskReport{State: v1.TaskSeen}); err != nil {
		t.Fatal(err)
	}
	if got, err := s.ReportTask(ctx, ws, b, uuid(1), v1.TaskReport{State: v1.TaskDone, At: now.Add(-time.Hour), ClientNow: now}); err != nil || states(got) != "done,done" {
		t.Fatalf("done before it was seen here: %v %+v", err, got)
	}

	// b sees that a is done, not what a said nor the photo; the leader sees both.
	forB, err := s.Task(ctx, ws, b, uuid(1))
	if err != nil || forB.Assignees[0].State != v1.TaskDone || forB.Assignees[0].Note != "" || forB.Assignees[0].Files != nil {
		t.Fatalf("b's view: %v %+v", err, forB)
	}
	forL, err := s.Task(ctx, ws, l, uuid(1))
	if err != nil || forL.Assignees[0].Note == "" || len(forL.Assignees[0].Files) != 1 {
		t.Fatalf("the leader's view: %v %+v", err, forL)
	}
	for who, want := range map[string]bool{a: true, l: true, b: false} {
		if sees, up, err := s.FileAccess(ctx, ws, who, voiceSHA); err != nil || sees != want || up != want {
			t.Errorf("the photo for %s: %v %v %v", who, sees, up, err)
		}
	}
	// Knowing the hash is not having the file.
	if _, err := s.ReportTask(ctx, ws, b, uuid(1), v1.TaskReport{State: v1.TaskDone, Files: []v1.MessageFile{photo}}); !errors.Is(err, store.ErrForbidden) {
		t.Fatalf("b sends a's photo: %v", err)
	}
	// Tapped by mistake: back to doing, and the photo of the report goes with it.
	if got, err := s.ReportTask(ctx, ws, a, uuid(1), v1.TaskReport{State: v1.TaskDoing}); err != nil || states(got) != "doing,done" || got.Assignees[0].Files != nil {
		t.Fatalf("back to doing: %v %+v", err, got)
	}
	if sees, _, err := s.FileAccess(ctx, ws, l, voiceSHA); err != nil || sees {
		t.Fatalf("the photo no report carries: %v %v", sees, err)
	}

	// One who may neither edit nor speak still sends the photo of a task given to them.
	perms := map[string]perm.Level{perm.ViewRows: perm.All}
	rs, err := s.Roles(ctx, ws)
	if err != nil {
		t.Fatal(err)
	}
	if _, err := s.UpdateRole(ctx, ws, l, perm.Base, v1.RoleUpdate{Permissions: perms}, rs[len(rs)-1].Version); err != nil {
		t.Fatal(err)
	}
	other := strings.Repeat("ab", 32)
	if _, _, err := s.StartUpload(ctx, ws, a, other, 3, "image/jpeg"); err != nil {
		t.Fatalf("an assignee's upload: %v", err)
	}
	yes := true
	if _, err := s.UpdateTask(ctx, ws, l, uuid(1), v1.TaskUpdate{Cancelled: &yes}, 1); err != nil {
		t.Fatal(err)
	}
	if _, _, err := s.StartUpload(ctx, ws, a, strings.Repeat("cd", 32), 3, "image/jpeg"); !errors.Is(err, store.ErrForbidden) {
		t.Fatalf("upload with no task left: %v", err)
	}
}

func taskFeature(t *testing.T, open Opener) {
	ctx := context.Background()
	c := newClock()
	tm := newTeam(t, open(t, c.Now))
	s, ws, l, a, b := tm.s, tm.ws, tm.lead.Member.ID, tm.a.Member.ID, tm.b.Member.ID
	if _, err := s.CreateLayer(ctx, ws, l, geoPoints()); err != nil {
		t.Fatal(err)
	}
	now := c.Now()
	if r := pushOne(t, s, ws, a, now, v1.Change{ID: uuid(100), Layer: layerA, Row: uuid(1), Set: map[string]merge.Edit{"f1": edit(`"灰岩"`, now)}}); r.Status != v1.Applied {
		t.Fatalf("push: %+v", r)
	}
	ref := &v1.MessageRef{Kind: "feature", Layer: layerA, Row: uuid(1)}
	give := func(id int, r *v1.MessageRef, to ...string) (v1.Task, error) {
		got, _, err := s.CreateTask(ctx, ws, l, v1.TaskInput{ID: uuid(id), Text: "补一块标本", Geometry: spot, Ref: r, Assignees: to})
		return got, err
	}
	if _, err := give(2, &v1.MessageRef{Kind: "feature", Layer: layerA, Row: uuid(99)}, a); !errors.Is(err, v1.ErrUnknownRow) {
		t.Fatalf("a row not there: %v", err)
	}
	if _, err := give(2, &v1.MessageRef{Kind: "feature", Layer: layerB, Row: uuid(1)}, a); !errors.Is(err, v1.ErrUnknownRow) {
		t.Fatalf("a row of another layer: %v", err)
	}
	if _, err := give(2, &v1.MessageRef{Kind: "place"}, a); !errors.Is(err, store.ErrInvalid) {
		t.Fatalf("a place as ref: %v", err)
	}
	got, err := give(2, ref, a, b)
	if err != nil || !reflect.DeepEqual(got.Ref, ref) || string(got.Geometry) != string(spot) {
		t.Fatalf("give a feature: %v %+v", err, got)
	}
	// A feature without a geometry is a place enough.
	if got, _, err := s.CreateTask(ctx, ws, l, v1.TaskInput{ID: uuid(3), Text: "x", Ref: ref, Assignees: []string{a}}); err != nil || got.Geometry != nil {
		t.Fatalf("no geometry: %v %+v", err, got)
	}

	// Members see their own rows only from here: b no longer sees where it is.
	if err := s.SetLayerOverride(ctx, ws, l, layerA, perm.Base, map[string]perm.Level{perm.ViewRows: perm.Own}); err != nil {
		t.Fatal(err)
	}
	forB, err := s.Task(ctx, ws, b, uuid(2))
	if err != nil || forB.Geometry != nil || forB.Ref == nil || !forB.Ref.Hidden || forB.Ref.Row != "" || forB.Ref.Layer != "" {
		t.Fatalf("b's view: %v %+v", err, forB)
	}
	if forA, err := s.Task(ctx, ws, a, uuid(2)); err != nil || forA.Geometry == nil || forA.Ref.Row != uuid(1) {
		t.Fatalf("a's view: %v %+v", err, forA)
	}
	var blind v1.CannotSeeError
	if _, err := give(4, ref, a, b); !errors.As(err, &blind) || !reflect.DeepEqual(blind.Members, []string{b}) {
		t.Fatalf("give b what they cannot see: %v", err)
	}
	if _, err := s.UpdateTask(ctx, ws, l, uuid(3), v1.TaskUpdate{Assignees: []string{a, b}}, 1); !errors.As(err, &blind) {
		t.Fatalf("add b: %v", err)
	}
	// Changing only the words does not ask again.
	text := "补两块"
	if _, err := s.UpdateTask(ctx, ws, l, uuid(2), v1.TaskUpdate{Text: &text}, 1); err != nil {
		t.Fatalf("change the text: %v", err)
	}
	// To a place on the map instead: everyone sees that.
	if _, err := s.UpdateTask(ctx, ws, l, uuid(2), v1.TaskUpdate{Place: &v1.TaskPlace{Geometry: spot}}, 2); err != nil {
		t.Fatal(err)
	}
	if forB, err := s.Task(ctx, ws, b, uuid(2)); err != nil || forB.Ref != nil || forB.Geometry == nil {
		t.Fatalf("b's view of a place: %v %+v", err, forB)
	}
	// The layer deleted, a still knows where to go.
	if _, err := s.DeleteLayer(ctx, ws, l, layerA); err != nil {
		t.Fatal(err)
	}
	if forA, err := s.Task(ctx, ws, a, uuid(3)); err != nil || forA.Ref == nil || forA.Ref.Hidden {
		t.Fatalf("after the layer went: %v %+v", err, forA)
	}
}

func taskPages(t *testing.T, open Opener) {
	ctx := context.Background()
	c := newClock()
	tm := newTeam(t, open(t, c.Now))
	s, ws, l, a, b := tm.s, tm.ws, tm.lead.Member.ID, tm.a.Member.ID, tm.b.Member.ID
	// Seven tasks, a's and b's in turn: a page counts what was looked at, so a reads on past b's.
	for i := 1; i <= 7; i++ {
		if _, _, err := s.CreateTask(ctx, ws, l, v1.TaskInput{ID: uuid(i), Text: fmt.Sprint(i), Geometry: spot, Assignees: []string{[]string{b, a}[i%2]}}); err != nil {
			t.Fatal(err)
		}
	}
	read := func(after int64, limit int) (ids, gone []string, seq int64) {
		for more := true; more; {
			page, err := s.Tasks(ctx, ws, a, after, limit)
			if err != nil {
				t.Fatal(err)
			}
			for _, x := range page.Tasks {
				ids = append(ids, x.Text)
			}
			gone, after, more = append(gone, page.Gone...), page.Seq, page.More
		}
		return ids, gone, after
	}
	ids, gone, seq := read(0, 2)
	if strings.Join(ids, ",") != "1,3,5,7" || gone != nil || seq != 7 {
		t.Fatalf("pages: %v %v %d", ids, gone, seq)
	}
	if ids, gone, again := read(seq, 2); ids != nil || gone != nil || again != seq {
		t.Fatalf("nothing new: %v %v %d", ids, gone, again)
	}
	if _, err := s.ReportTask(ctx, ws, a, uuid(3), v1.TaskReport{State: v1.TaskDone}); err != nil {
		t.Fatal(err)
	}
	if _, err := s.UpdateTask(ctx, ws, l, uuid(5), v1.TaskUpdate{Assignees: []string{b}}, 1); err != nil {
		t.Fatal(err)
	}
	if _, err := s.ReportTask(ctx, ws, b, uuid(2), v1.TaskReport{State: v1.TaskDone}); err != nil {
		t.Fatal(err)
	}
	if ids, gone, seq := read(seq, 0); strings.Join(ids, ",") != "3" || !reflect.DeepEqual(gone, []string{uuid(5)}) || seq != 10 {
		t.Fatalf("what changed: %v %v %d", ids, gone, seq)
	}
	if _, err := s.Tasks(ctx, ws, "nobody", 0, 0); !errors.Is(err, store.ErrForbidden) {
		t.Fatalf("a stranger: %v", err)
	}
}
