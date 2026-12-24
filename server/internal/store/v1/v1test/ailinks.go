package v1test

import (
	"context"
	"errors"
	"fmt"
	"strings"
	"testing"
	"time"

	"github.com/GeoCrew-Dev/GeoCrew/server/internal/merge"
	"github.com/GeoCrew-Dev/GeoCrew/server/internal/perm"
	"github.com/GeoCrew-Dev/GeoCrew/server/internal/store"
	v1 "github.com/GeoCrew-Dev/GeoCrew/server/internal/store/v1"
)

// AI links (protocol 18.1, 18.2): one's own, for a time, gone with whoever made it; writing off until the leader says.
func aiLinks(t *testing.T, open Opener) {
	ctx := context.Background()
	c := newClock()
	tm := newTeam(t, open(t, c.Now))
	s, ws, l, a, b := tm.s, tm.ws, tm.lead.Member.ID, tm.a.Member.ID, tm.b.Member.ID

	for _, bad := range []struct {
		name string
		days int
	}{{"", 7}, {strings.Repeat("长", 65), 7}, {"电脑", 31}, {"电脑", -1}} {
		if _, _, err := s.CreateAILink(ctx, ws, a, bad.name, bad.days, false); !errors.Is(err, store.ErrInvalid) {
			t.Fatalf("%+v: %v", bad, err)
		}
	}
	if _, _, err := s.CreateAILink(ctx, ws, "nobody", "电脑", 7, false); !errors.Is(err, store.ErrForbidden) {
		t.Fatalf("a stranger: %v", err)
	}
	if _, _, err := s.CreateAILink(ctx, ws, a, "电脑", 7, true); !errors.Is(err, v1.ErrAIWriteOff) {
		t.Fatalf("writing is off in a new workspace: %v", err)
	}
	one, token, err := s.CreateAILink(ctx, ws, a, " 办公室的电脑 ", 0, false)
	if err != nil || one.Name != "办公室的电脑" || one.Write || one.ExpiresAt.Sub(one.CreatedAt) != 7*24*time.Hour || token == "" {
		t.Fatalf("made: %v %+v", err, one)
	}
	got, m, err := s.UseAILink(ctx, ws, token)
	if err != nil || got.ID != one.ID || m.ID != a || got.Write {
		t.Fatalf("used: %v %+v %+v", err, got, m)
	}
	// It is no device token, and a device token no link.
	if _, _, err := s.Authenticate(ctx, ws, token); !errors.Is(err, store.ErrUnauthorized) {
		t.Fatalf("a link signs in as a device: %v", err)
	}
	for _, bad := range []string{"", tm.a.Token, token + "x"} {
		if _, _, err := s.UseAILink(ctx, ws, bad); !errors.Is(err, store.ErrUnauthorized) {
			t.Fatalf("%q: %v", bad, err)
		}
	}
	other, err := s.CreateWorkspace(ctx, "别的", "乙", "S24", "")
	if err != nil {
		t.Fatal(err)
	}
	if _, _, err := s.UseAILink(ctx, other.Workspace.ID, token); !errors.Is(err, store.ErrUnauthorized) {
		t.Fatalf("another workspace: %v", err)
	}

	// Writing: the leader turns it on, and off again for links there already.
	if err := s.SetAIWrite(ctx, ws, a, true); !errors.Is(err, store.ErrForbidden) {
		t.Fatalf("a member turns writing on: %v", err)
	}
	if err := s.SetAIWrite(ctx, ws, l, true); err != nil {
		t.Fatal(err)
	}
	pen, writing, err := s.CreateAILink(ctx, ws, a, "能派任务的", 30, true)
	if err != nil || !pen.Write {
		t.Fatalf("a writing link: %v %+v", err, pen)
	}
	if got, _, _ := s.UseAILink(ctx, ws, writing); !got.Write {
		t.Fatal("it cannot write")
	}
	if got, _, _ := s.UseAILink(ctx, ws, token); got.Write {
		t.Fatal("one made to read writes")
	}
	if err := s.SetAIWrite(ctx, ws, l, false); err != nil {
		t.Fatal(err)
	}
	if got, _, err := s.UseAILink(ctx, ws, writing); err != nil || got.Write {
		t.Fatalf("writing is off again: %v %+v", err, got)
	}

	// Who sees which; whose they are to end.
	theirs, _, err := s.CreateAILink(ctx, ws, b, "乙的", 1, false)
	if err != nil {
		t.Fatal(err)
	}
	list := func(who string) string {
		t.Helper()
		on, links, err := s.AILinks(ctx, ws, who)
		if err != nil || on {
			t.Fatalf("list: %v %v", err, on)
		}
		var out []string
		for _, l := range links {
			out = append(out, l.Name)
			if l.ID == one.ID && l.LastUsedAt == nil {
				t.Error("used, and not said when")
			}
		}
		return strings.Join(out, " ")
	}
	if x, y := list(l), list(a); x != "乙的 能派任务的 办公室的电脑" || y != "能派任务的 办公室的电脑" {
		t.Fatalf("leader %q, member %q", x, y)
	}
	if err := s.DeleteAILink(ctx, ws, a, theirs.ID); !errors.Is(err, store.ErrNotFound) {
		t.Fatalf("ends another's: %v", err)
	}
	if err := s.DeleteAILink(ctx, ws, l, pen.ID); err != nil {
		t.Fatalf("the leader ends one: %v", err)
	}
	if _, _, err := s.UseAILink(ctx, ws, writing); !errors.Is(err, store.ErrUnauthorized) {
		t.Fatalf("ended: %v", err)
	}
	log, err := s.Audit(ctx, ws, l, 0, 0)
	if err != nil || log[0].Action != v1.AuditAILinkDelete || log[1].Action != v1.AuditAILink {
		t.Fatalf("audit: %v %+v", err, log)
	}
	for _, e := range log {
		if strings.Contains(string(e.Detail), token) || strings.Contains(string(e.Detail), writing) {
			t.Fatalf("a token in the log: %s", e.Detail)
		}
	}

	// Without the permission it rests; with it, it works again.
	base := func(on perm.Level) {
		t.Helper()
		roles, err := s.Roles(ctx, ws)
		if err != nil {
			t.Fatal(err)
		}
		for _, r := range roles {
			if r.ID == perm.Base {
				p := map[string]perm.Level{}
				for k, x := range r.Permissions {
					p[k] = x
				}
				p[perm.CreateAILinks] = on
				if _, err := s.UpdateRole(ctx, ws, l, perm.Base, v1.RoleUpdate{Permissions: p}, r.Version); err != nil {
					t.Fatal(err)
				}
			}
		}
	}
	base(perm.None)
	if _, _, err := s.UseAILink(ctx, ws, token); !errors.Is(err, store.ErrForbidden) {
		t.Fatalf("no longer allowed: %v", err)
	}
	if _, _, err := s.CreateAILink(ctx, ws, a, "再来一个", 7, false); !errors.Is(err, store.ErrForbidden) {
		t.Fatalf("no longer allowed to make one: %v", err)
	}
	base(perm.All)
	if _, _, err := s.UseAILink(ctx, ws, token); err != nil {
		t.Fatalf("allowed again: %v", err)
	}

	// So many at a time; past its time, or with its maker gone, a link is nothing.
	for i := 1; i < v1.MaxAILinks; i++ {
		if _, _, err := s.CreateAILink(ctx, ws, a, "多", 1, false); err != nil {
			t.Fatal(i, err)
		}
	}
	if _, _, err := s.CreateAILink(ctx, ws, a, "太多", 1, false); !errors.Is(err, store.ErrInvalid) {
		t.Fatalf("one too many: %v", err)
	}
	c.Advance(25 * time.Hour)
	if list(a) != "办公室的电脑" {
		t.Fatalf("those of a day are still there: %q", list(a))
	}
	if _, _, err := s.CreateAILink(ctx, ws, a, "又有地方了", 1, false); err != nil {
		t.Fatal(err)
	}
	if err := s.RemoveMember(ctx, ws, l, a); err != nil {
		t.Fatal(err)
	}
	if _, _, err := s.UseAILink(ctx, ws, token); !errors.Is(err, store.ErrUnauthorized) {
		t.Fatalf("their maker is gone: %v", err)
	}
	if list(l) != "" {
		t.Fatalf("still listed: %q", list(l))
	}
	c.Advance(7 * 24 * time.Hour)
	yes := true
	if _, err := s.UpdateWorkspace(ctx, ws, l, v1.WorkspaceUpdate{Archived: &yes}); err != nil {
		t.Fatal(err)
	}
	if _, _, err := s.CreateAILink(ctx, ws, b, "解散以后", 1, false); !errors.Is(err, store.ErrArchived) {
		t.Fatalf("archived: %v", err)
	}
}

// What the tools for AI read (protocol 18.3): only what may be taken out.
func aiRows(t *testing.T, open Opener) {
	ctx := context.Background()
	c := newClock()
	tm := newTeam(t, open(t, c.Now))
	s, ws, l, a, b := tm.s, tm.ws, tm.lead.Member.ID, tm.a.Member.ID, tm.b.Member.ID
	if _, err := s.CreateLayer(ctx, ws, l, geoPoints()); err != nil {
		t.Fatal(err)
	}
	t0 := time.Date(2026, 11, 26, 7, 0, 0, 0, time.UTC)
	n := 900
	push := func(who string, c v1.Change) {
		t.Helper()
		n++
		c.ID = uuid(n)
		var err error
		if c.BaseSeq, err = s.Seq(ctx, ws); err != nil {
			t.Fatal(err)
		}
		if r := pushOne(t, s, ws, who, t0, c); r.Status != v1.Applied {
			t.Fatalf("push: %+v", r)
		}
	}
	set := func(value string) map[string]merge.Edit { return map[string]merge.Edit{"f1": edit(value, t0)} }
	ofA, ofB, gone, back := uuid(1), uuid(2), uuid(3), uuid(4)
	push(a, v1.Change{Layer: layerA, Row: ofA, Set: set(`"D001"`)})
	push(b, v1.Change{Layer: layerA, Row: ofB, Set: set(`"D002"`)})
	push(a, v1.Change{Layer: layerA, Row: gone, Set: set(`"D003"`)})
	push(a, v1.Change{Layer: layerA, Row: back, Set: set(`"D004"`)})
	yes, no := edit(`true`, t0), edit(`false`, t0.Add(time.Second))
	push(a, v1.Change{Layer: layerA, Row: gone, Delete: &yes})
	push(a, v1.Change{Layer: layerA, Row: back, Delete: &yes})
	push(a, v1.Change{Layer: layerA, Row: back, Delete: &no})
	take := func(who string) string {
		t.Helper()
		var out []string
		whose, err := s.TakeRows(ctx, ws, who, layerA, func(r v1.Row) error {
			out = append(out, strings.Trim(string(r.Fields["f1"].Value), `"`))
			return nil
		})
		if err != nil {
			t.Fatal(err)
		}
		return strings.Join(append(out, fmt.Sprint(perm.Name(perm.KeepRows, whose))), " ")
	}
	if got := take(l); got != "D001 D002 D004 all" {
		t.Fatalf("leader: %s", got)
	}
	for _, x := range []struct {
		keep perm.Level
		want string
	}{{perm.All, "D001 D002 D004 all"}, {perm.Own, "D001 D004 own"}, {perm.None, "none"}} {
		if err := s.SetLayerOverride(ctx, ws, l, layerA, perm.Base, map[string]perm.Level{perm.KeepRows: x.keep}); err != nil {
			t.Fatal(err)
		}
		if got := take(a); got != x.want {
			t.Errorf("keep_rows %v: %s, want %s", x.keep, got, x.want)
		}
	}
	if err := s.SetLayerOverride(ctx, ws, l, layerA, perm.Base, map[string]perm.Level{perm.ViewLayer: perm.None}); err != nil {
		t.Fatal(err)
	}
	for who, layer := range map[string]string{a: layerA, l: layerB, "nobody": layerA} {
		if _, err := s.TakeRows(ctx, ws, who, layer, func(v1.Row) error { return nil }); !errors.Is(err, store.ErrNotFound) {
			t.Errorf("%s in %s: %v", who, layer, err)
		}
	}

	photo := func(row, of, name string) {
		push(a, v1.Change{Layer: v1.TableAttachments, Row: row, Set: map[string]merge.Edit{"target_layer": edit(`"`+layerA+`"`, t0), "target_row": edit(`"`+of+`"`, t0),
			"file": edit(`"`+strings.Repeat("a", 64)+`"`, t0), "type": edit(`"image/jpeg"`, t0), "name": edit(`"`+name+`"`, t0)}})
	}
	if err := s.SetLayerOverride(ctx, ws, l, layerA, perm.Base, map[string]perm.Level{perm.ViewLayer: perm.All}); err != nil {
		t.Fatal(err)
	}
	photo(uuid(60), ofA, "露头.jpg")
	photo(uuid(61), back, "别的.jpg")
	// How many each sees: the deleted one and the photos are not counted.
	if err := s.SetLayerOverride(ctx, ws, l, layerA, perm.Base, map[string]perm.Level{perm.ViewRows: perm.Own}); err != nil {
		t.Fatal(err)
	}
	for who, want := range map[string]int{l: 3, a: 2, b: 1} {
		if n, err := s.CountRows(ctx, ws, who); err != nil || len(n) != 1 || n[layerA] != want {
			t.Errorf("count: %v %v, want %d", err, n, want)
		}
	}
	if err := s.SetLayerOverride(ctx, ws, l, layerA, perm.Base, map[string]perm.Level{perm.ViewLayer: perm.None}); err != nil {
		t.Fatal(err)
	}
	if n, err := s.CountRows(ctx, ws, a); err != nil || len(n) != 0 {
		t.Errorf("a layer they do not see: %v %v", err, n)
	}
	if _, err := s.CountRows(ctx, ws, "nobody"); !errors.Is(err, store.ErrForbidden) {
		t.Errorf("nobody: %v", err)
	}
	if err := s.SetLayerOverride(ctx, ws, l, layerA, perm.Base, nil); err != nil {
		t.Fatal(err)
	}
	if files, err := s.RowFiles(ctx, ws, ofA); err != nil || len(files) != 1 || files[0].Name != "露头.jpg" || files[0].Type != "image/jpeg" {
		t.Errorf("files: %v %+v", err, files)
	}

	if r, err := s.RowReview(ctx, ws, layerA, ofA); err != nil || r != nil {
		t.Errorf("not under review: %v %+v", err, r)
	}
	if _, err := s.SetReviewLayer(ctx, ws, l, layerA, true); err != nil {
		t.Fatal(err)
	}
	if r, err := s.RowReview(ctx, ws, layerA, ofA); err != nil || r == nil || r.State != v1.ReviewPending || r.Verdict != nil {
		t.Errorf("not looked at yet: %v %+v", err, r)
	}
	seq, err := s.Seq(ctx, ws)
	if err != nil {
		t.Fatal(err)
	}
	if _, _, err := s.Review(ctx, ws, l, v1.ReviewInput{State: v1.ReviewReturned, Note: "补照片", BaseSeq: seq, Rows: []v1.ReviewRow{{Layer: layerA, Row: ofA}}}); err != nil {
		t.Fatal(err)
	}
	if r, err := s.RowReview(ctx, ws, layerA, ofA); err != nil || r.State != v1.ReviewReturned || r.Verdict == nil || r.Verdict.Note != "补照片" {
		t.Errorf("returned: %v %+v", err, r)
	}

	link := v1.AILink{Name: "电脑", Member: a}
	if err := s.NoteAITask(ctx, ws, link, "t1"); err != nil {
		t.Fatal(err)
	}
	if log, err := s.Audit(ctx, ws, l, 0, 0); err != nil || log[0].Action != v1.AuditAITask || log[0].Target != "t1" || !strings.Contains(string(log[0].Detail), "电脑") {
		t.Errorf("audit: %v %+v", err, log)
	}
}
