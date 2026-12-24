package v1test

import (
	"context"
	"encoding/json"
	"errors"
	"strings"
	"testing"
	"time"

	"github.com/GeoCrew-Dev/GeoCrew/server/internal/merge"
	"github.com/GeoCrew-Dev/GeoCrew/server/internal/perm"
	"github.com/GeoCrew-Dev/GeoCrew/server/internal/store"
	v1 "github.com/GeoCrew-Dev/GeoCrew/server/internal/store/v1"
)

// Reviews (protocol 15): which layers, passing and returning, what makes a
// row pending again, and who sees what.
func reviews(t *testing.T, open Opener) {
	ctx := context.Background()
	c := newClock()
	tm := newTeam(t, open(t, c.Now))
	s, ws, l, a, b := tm.s, tm.ws, tm.lead.Member.ID, tm.a.Member.ID, tm.b.Member.ID
	if _, err := s.CreateLayer(ctx, ws, l, geoPoints()); err != nil {
		t.Fatal(err)
	}
	other := geoPoints()
	other.ID, other.Name = layerB, "别的"
	if _, err := s.CreateLayer(ctx, ws, l, other); err != nil {
		t.Fatal(err)
	}
	t0 := time.Date(2026, 11, 26, 7, 0, 0, 0, time.UTC)
	n := 900
	push := func(who string, c v1.Change) v1.Result {
		t.Helper()
		n++
		c.ID = uuid(n)
		r := pushOne(t, s, ws, who, t0, c)
		if r.Status != v1.Applied {
			t.Fatalf("push: %+v", r)
		}
		return r
	}
	set := func(field, value string) map[string]merge.Edit {
		return map[string]merge.Edit{field: edit(value, t0)}
	}
	ofA, ofB, elsewhere := uuid(1), uuid(2), uuid(3)
	push(a, v1.Change{Layer: layerA, Row: ofA, Set: set("f1", `"D001"`)})
	push(b, v1.Change{Layer: layerA, Row: ofB, Set: set("f1", `"D002"`)})
	push(b, v1.Change{Layer: layerB, Row: elsewhere, Set: set("f1", `"X"`)})
	seq := func() int64 {
		t.Helper()
		x, err := s.Seq(ctx, ws)
		if err != nil {
			t.Fatal(err)
		}
		return x
	}
	rows := func(ids ...string) (out []v1.ReviewRow) {
		for _, id := range ids {
			out = append(out, v1.ReviewRow{Layer: layerA, Row: id})
		}
		return out
	}

	// The leader says which layers; nobody else, and only layers there are.
	if _, err := s.SetReviewLayer(ctx, ws, a, layerA, true); !errors.Is(err, store.ErrForbidden) {
		t.Fatalf("a member puts a layer under review: %v", err)
	}
	if _, err := s.SetReviewLayer(ctx, ws, l, uuid(77), true); !errors.Is(err, store.ErrNotFound) {
		t.Fatalf("no such layer: %v", err)
	}
	for range 2 {
		if on, err := s.SetReviewLayer(ctx, ws, l, layerA, true); err != nil || len(on) != 1 || on[0] != layerA {
			t.Fatalf("under review: %v %v", err, on)
		}
	}
	if x, err := s.ReviewSeq(ctx, ws); err != nil || x != 1 {
		t.Fatalf("saying it twice changes nothing: %v %d", err, x)
	}

	// Marking: refused whole when it makes no sense, row by row otherwise.
	for name, bad := range map[string]v1.ReviewInput{
		"no state":         {Rows: rows(ofA)},
		"returned, no why": {State: v1.ReviewReturned, Note: "  ", Rows: rows(ofA)},
		"pending, a note":  {State: v1.ReviewPending, Note: "x", Rows: rows(ofA)},
		"too long":         {State: v1.ReviewPassed, Note: strings.Repeat("长", v1.MaxReviewNote+1), Rows: rows(ofA)},
		"no rows":          {State: v1.ReviewPassed},
		"a row twice":      {State: v1.ReviewPassed, Rows: rows(ofA, ofA)},
	} {
		if _, _, err := s.Review(ctx, ws, l, bad); !errors.Is(err, store.ErrInvalid) {
			t.Fatalf("%s: %v", name, err)
		}
	}
	if _, _, err := s.Review(ctx, ws, a, v1.ReviewInput{State: v1.ReviewPassed, BaseSeq: seq(), Rows: rows(ofA)}); !errors.Is(err, store.ErrForbidden) {
		t.Fatalf("without review: %v", err)
	}
	mark := func(state, note string, base int64, ids ...string) ([]v1.Review, string) {
		t.Helper()
		done, refused, err := s.Review(ctx, ws, l, v1.ReviewInput{State: state, Note: note, BaseSeq: base, Rows: rows(ids...)})
		if err != nil {
			t.Fatal(err)
		}
		var why []string
		for _, r := range refused {
			why = append(why, r.Error)
		}
		return done, strings.Join(why, ",")
	}
	done, why := mark(v1.ReviewReturned, " 缺产状 ", seq(), ofA, uuid(50))
	if len(done) != 1 || why != "unknown_row" || done[0].Row != ofA || done[0].State != v1.ReviewReturned || done[0].Verdict.Note != "缺产状" || done[0].Verdict.By != l || done[0].Owner != a || !done[0].Verdict.At.Equal(c.at) {
		t.Fatalf("return: %+v %s", done, why)
	}
	_, refused, err := s.Review(ctx, ws, l, v1.ReviewInput{State: v1.ReviewPassed, BaseSeq: seq(), Rows: []v1.ReviewRow{{Layer: layerB, Row: elsewhere}, {Layer: layerB, Row: ofB}}})
	if err != nil || len(refused) != 2 || refused[0].Error != v1.ReviewNotReviewed || refused[1].Error != v1.ReviewUnknownRow {
		t.Fatalf("a layer not under review, and a row of another layer: %v %+v", err, refused)
	}
	// Sent again, nothing changes.
	if again, _ := mark(v1.ReviewReturned, "缺产状", seq(), ofA); again[0].Seq != done[0].Seq {
		t.Fatalf("the same again: %+v", again)
	}

	page := func(who string, after int64) v1.ReviewPage {
		t.Helper()
		p, err := s.Reviews(ctx, ws, who, after, 0)
		if err != nil {
			t.Fatal(err)
		}
		return p
	}
	state := func(row string) string {
		t.Helper()
		for _, r := range page(l, 0).Reviews {
			if r.Row == row {
				if r.Verdict == nil {
					return r.State
				}
				return r.State + " after " + r.Verdict.State
			}
		}
		return "none"
	}
	if p := page(a, 0); len(p.Layers) != 1 || len(p.Reviews) != 1 || p.Reviews[0].Owner != a || p.Reviews[0].Verdict.Note != "缺产状" || p.More || page(a, p.Seq).Reviews == nil || len(page(a, p.Seq).Reviews) != 0 {
		t.Fatalf("a reads: %+v", p)
	}

	// What was reviewed has changed since the reviewer pulled it: refused.
	before := seq()
	push(a, v1.Change{Layer: layerA, Row: ofA, BaseSeq: before, Set: set("f1", `"D001a"`)})
	if got := state(ofA); got != "pending after returned" {
		t.Fatalf("changed by its collector: %s", got)
	}
	if done, why := mark(v1.ReviewPassed, "", before, ofA, ofB); why != "changed" || len(done) != 1 || done[0].Row != ofB {
		t.Fatalf("changed meanwhile: %+v %s", done, why)
	}
	if _, why := mark(v1.ReviewPassed, "", seq(), ofA); why != "" || state(ofA) != "passed after passed" {
		t.Fatalf("pass: %s %s", why, state(ofA))
	}

	// A photo added to it is a change too, and the reviewer has not seen it.
	before = seq()
	photo := push(a, v1.Change{Layer: v1.TableAttachments, Row: uuid(60), Set: map[string]merge.Edit{
		"target_layer": edit(`"`+layerA+`"`, t0), "target_row": edit(`"`+ofA+`"`, t0), "file": edit(`"`+strings.Repeat("a", 64)+`"`, t0), "type": edit(`"image/jpeg"`, t0)}})
	if got := state(ofA); got != "pending after passed" {
		t.Fatalf("a photo was added: %s", got)
	}
	if _, why := mark(v1.ReviewPassed, "", before, ofA); why != "changed" {
		t.Fatalf("a photo not seen: %q", why)
	}
	mark(v1.ReviewPassed, "很好", seq(), ofA)
	push(a, v1.Change{Layer: v1.TableAttachments, Row: uuid(60), BaseSeq: photo.Seq, Delete: &merge.Edit{Value: json.RawMessage("true"), EditedAt: t0}})
	if got := state(ofA); got != "pending after passed" {
		t.Fatalf("a photo was deleted: %s", got)
	}
	if got := state(ofB); got != "passed after passed" {
		t.Fatalf("another row's photo: %s", got)
	}
	// Taken back, it is as if never reviewed.
	mark(v1.ReviewPending, "", seq(), ofB)
	if got := state(ofB); got != "pending" {
		t.Fatalf("taken back: %s", got)
	}

	// A change refused changes nothing; a deleted row cannot be reviewed, and comes back pending.
	mark(v1.ReviewPassed, "", seq(), ofB)
	if r := pushOne(t, s, ws, a, t0, v1.Change{ID: uuid(990), Layer: layerA, Row: ofB, Set: set("f2", `"three"`)}); r.Status != v1.Rejected || state(ofB) != "passed after passed" {
		t.Fatalf("a rejected change: %+v %s", r, state(ofB))
	}
	push(b, v1.Change{Layer: layerA, Row: ofB, BaseSeq: seq(), Delete: &merge.Edit{Value: json.RawMessage("true"), EditedAt: t0}})
	if _, why := mark(v1.ReviewPassed, "", seq(), ofB); why != "unknown_row" {
		t.Fatalf("a deleted row: %q", why)
	}
	push(b, v1.Change{Layer: layerA, Row: ofB, BaseSeq: seq(), Delete: &merge.Edit{Value: json.RawMessage("false"), EditedAt: t0}})
	if got := state(ofB); got != "pending after passed" {
		t.Fatalf("restored: %s", got)
	}

	// Members who see their own rows only see those rows' reviews only.
	mark(v1.ReviewReturned, "补照片", seq(), ofA, ofB)
	rs, err := s.Roles(ctx, ws)
	if err != nil {
		t.Fatal(err)
	}
	perms := map[string]perm.Level{}
	for k, v := range rs[len(rs)-1].Permissions {
		perms[k] = v
	}
	perms[perm.ViewRows], perms[perm.Review] = perm.Own, perm.All
	if _, err := s.UpdateRole(ctx, ws, l, perm.Base, v1.RoleUpdate{Permissions: perms}, rs[len(rs)-1].Version); err != nil {
		t.Fatal(err)
	}
	p := page(a, 0)
	if len(p.Reviews) != 1 || p.Reviews[0].Row != ofA || p.Seq != page(l, 0).Seq {
		t.Fatalf("a sees their own only, and is up to date: %+v", p)
	}
	// With review, still not what they cannot see.
	if _, refused, err := s.Review(ctx, ws, a, v1.ReviewInput{State: v1.ReviewPassed, BaseSeq: seq(), Rows: rows(ofB)}); err != nil || len(refused) != 1 || refused[0].Error != v1.ReviewUnknownRow {
		t.Fatalf("a row not seen: %v %+v", err, refused)
	}

	// In pages, nothing is left out; no longer under review, the reviews are kept.
	first, err := s.Reviews(ctx, ws, l, 0, 1)
	if err != nil || !first.More || len(first.Reviews) != 1 {
		t.Fatalf("a page of one: %v %+v", err, first)
	}
	if rest := page(l, first.Seq); rest.More || len(rest.Reviews) != 1 || rest.Reviews[0].Row == first.Reviews[0].Row {
		t.Fatalf("the rest: %+v", rest)
	}
	if on, err := s.SetReviewLayer(ctx, ws, l, layerA, false); err != nil || len(on) != 0 {
		t.Fatalf("no longer: %v %v", err, on)
	}
	if p := page(l, 0); len(p.Layers) != 0 || len(p.Reviews) != 2 {
		t.Fatalf("kept: %+v", p)
	}
}
