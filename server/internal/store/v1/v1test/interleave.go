package v1test

import (
	"bytes"
	"context"
	"encoding/json"
	"fmt"
	"math/rand"
	"sort"
	"testing"
	"time"

	"github.com/GeoCrew-Dev/GeoCrew/server/internal/merge"
	v1 "github.com/GeoCrew-Dev/GeoCrew/server/internal/store/v1"
)

// nothingIsLost interleaves three members' phones at random through the
// store, as the phones would use it (protocol 6, 8; ADR 0008): edits and
// deletes made offline, pushes, pulls and conflict resolutions, with skewed
// clocks. After every push and resolution it checks that each value sent
// either made it into its row or is kept in a conflict record, that no value
// the sender had not seen is overwritten without one, and that a delete
// either happened or is kept as one; at the end, that every conflict made
// comes back in a pull. The rules alone are checked in package merge; this
// is the store keeping them, row after row, with bases from pulls.
func nothingIsLost(t *testing.T, open Opener) {
	for _, seed := range []int64{7, 11, 29} {
		t.Run(fmt.Sprint("seed", seed), func(t *testing.T) { interleave(t, open, seed) })
	}
}

func interleave(t *testing.T, open Opener, seed int64) {
	ctx := context.Background()
	tm := newTeam(t, open(t, clock()))
	s := tm.s
	layer := uuid(7000)
	in := v1.LayerInput{ID: layer, Name: "交错", GeometryType: "Point", CRS: "EPSG:4490", Fields: []v1.FieldDef{
		{ID: "f1", Name: "甲", Type: "string"}, {ID: "f2", Name: "乙", Type: "integer"}, {ID: "f3", Name: "丙", Type: "string"},
	}}
	lay, err := s.CreateLayer(ctx, tm.ws, tm.lead.Member.ID, in)
	if err != nil {
		t.Fatal(err)
	}

	// What a phone has not sent of a row yet.
	type pending struct {
		set map[string]merge.Edit
		del *merge.Edit
	}
	type phone struct {
		member  string
		skew    time.Duration
		since   int64
		base    map[string]int64 // per row: the seq it was pulled at, or that made it (protocol 8.2)
		onSrv   map[string]bool  // rows the server has, as far as this phone knows
		deleted map[string]bool  // rows deleted, as last pulled
		pending map[string]*pending
	}
	phones := []*phone{
		{member: tm.lead.Member.ID},
		{member: tm.a.Member.ID, skew: 41 * time.Minute},
		{member: tm.b.Member.ID, skew: -3 * time.Hour},
	}
	for _, p := range phones {
		p.base, p.onSrv, p.deleted, p.pending = map[string]int64{}, map[string]bool{}, map[string]bool{}, map[string]*pending{}
	}
	rng := rand.New(rand.NewSource(seed))
	now := time.Date(2026, 11, 29, 8, 0, 0, 0, time.UTC)
	lastID, rows := 7000, 0
	newID := func() string { lastID++; return uuid(lastID) }
	value := func(field string, n int) json.RawMessage {
		if field == "f2" {
			return json.RawMessage(fmt.Sprint(n))
		}
		return json.RawMessage(fmt.Sprintf(`"v%d"`, n))
	}
	recorded := func(cs []v1.Conflict, kind, field string, v json.RawMessage) bool {
		for _, k := range cs {
			if k.Kind == kind && k.Field == field && k.Lost != nil && sameJSON(k.Lost.Value, v) {
				return true
			}
		}
		return false
	}
	isTrue := func(f *merge.Field) bool { return f != nil && string(f.Value) == "true" }
	made := map[string]v1.Conflict{}
	kinds := map[string]int{}
	edits, pushes, resolved := 0, 0, 0

	for step := 0; step < 1500; step++ {
		now = now.Add(time.Duration(1+rng.Intn(90)) * time.Second)
		// Halfway, the leader deletes a field the phones go on editing: those edits are kept as conflicts.
		if step == 750 {
			if _, err := s.ChangeSchema(ctx, tm.ws, tm.lead.Member.ID, layer, lay.SchemaVersion, []v1.SchemaOp{{Op: "delete_field", ID: "f3"}}); err != nil {
				t.Fatal(err)
			}
		}
		p := phones[rng.Intn(len(phones))]
		waiting := func(row string) *pending {
			pd := p.pending[row]
			if pd == nil {
				pd = &pending{set: map[string]merge.Edit{}}
				p.pending[row] = pd
			}
			return pd
		}
		switch r := rng.Intn(20); {
		case r < 11: // an edit on the phone: to a row it has that is not deleted, or a new one
			var live []string
			for _, row := range sortedKeys(p.base) {
				if !p.deleted[row] {
					live = append(live, row)
				}
			}
			row := ""
			if len(live) == 0 || (rows < 12 && rng.Intn(6) == 0) {
				row = newID()
				rows++
				p.base[row] = 0
			} else {
				row = live[rng.Intn(len(live))]
			}
			f := []string{"f1", "f2", "f3"}[rng.Intn(3)]
			edits++
			waiting(row).set[f] = merge.Edit{Value: value(f, edits), EditedAt: now.Add(p.skew)}

		case r < 13: // a delete, or a restore of one it pulled, of a row the server has
			var have []string
			for _, row := range sortedKeys(p.base) {
				if p.onSrv[row] {
					have = append(have, row)
				}
			}
			if len(have) == 0 {
				continue
			}
			row := have[rng.Intn(len(have))]
			v := "true"
			if p.deleted[row] {
				v = "false"
			}
			waiting(row).del = &merge.Edit{Value: json.RawMessage(v), EditedAt: now.Add(p.skew)}

		case r < 16: // a push of all that waits, a row per change
			if len(p.pending) == 0 {
				continue
			}
			var changes []v1.Change
			before := map[string]v1.Row{}
			for _, row := range sortedKeys(p.pending) {
				pd := p.pending[row]
				changes = append(changes, v1.Change{ID: newID(), Layer: layer, Row: row, BaseSeq: p.base[row], Set: pd.set, Delete: pd.del})
				if had, _, err := s.Row(ctx, tm.ws, row); err == nil {
					before[row] = had
				}
			}
			results, _, err := s.Push(ctx, tm.ws, p.member, now.Add(p.skew), changes)
			if err != nil || len(results) != len(changes) {
				t.Fatalf("step %d: push: %v %+v", step, err, results)
			}
			pushes++
			for i, res := range results {
				c := changes[i]
				if res.Status != v1.Applied {
					t.Fatalf("step %d: %s's change to %s: %+v", step, p.member, c.Row, res)
				}
				for _, k := range res.Conflicts {
					made[k.ID] = k
					kinds[k.Kind]++
				}
				after, _, err := s.Row(ctx, tm.ws, c.Row)
				if err != nil {
					t.Fatal(err)
				}
				for f, e := range c.Set {
					if !sameJSON(after.Fields[f].Value, e.Value) && !recorded(res.Conflicts, merge.KindValue, f, e.Value) &&
						!recorded(res.Conflicts, merge.KindDeletedField, f, e.Value) {
						t.Fatalf("step %d: %s's %s=%s on %s vanished", step, p.member, f, e.Value, c.Row)
					}
				}
				if old, ok := before[c.Row]; ok {
					for f := range c.Set {
						of, had := old.Fields[f]
						if had && of.Seq > c.BaseSeq && !sameJSON(after.Fields[f].Value, of.Value) && !recorded(res.Conflicts, merge.KindValue, f, of.Value) {
							t.Fatalf("step %d: %s=%s on %s, which %s had not seen, was overwritten unrecorded", step, f, of.Value, c.Row, p.member)
						}
					}
					// A delete made meanwhile, which these edits undo, is kept as a conflict.
					if isTrue(old.Deleted) && old.Deleted.Seq > c.BaseSeq && len(c.Set) > 0 && c.Delete == nil {
						if isTrue(after.Deleted) || !recorded(res.Conflicts, merge.KindDeleteOverridden, "", old.Deleted.Value) {
							t.Fatalf("step %d: the delete of %s made meanwhile was undone unrecorded: %+v", step, c.Row, res.Conflicts)
						}
					}
				}
				if c.Delete != nil && string(c.Delete.Value) == "true" && !isTrue(after.Deleted) &&
					!recorded(res.Conflicts, merge.KindDeleteRejected, "", c.Delete.Value) {
					t.Fatalf("step %d: %s's delete of %s vanished", step, p.member, c.Row)
				}
				// A restore always takes.
				if c.Delete != nil && string(c.Delete.Value) == "false" && isTrue(after.Deleted) {
					t.Fatalf("step %d: %s's restore of %s did not take", step, p.member, c.Row)
				}
				// A row it made: the seq that made it is a base, nobody having changed it before (protocol 8.2).
				if c.BaseSeq == 0 {
					p.base[c.Row] = res.Seq
				}
				p.onSrv[c.Row] = true
			}
			p.pending = map[string]*pending{}

		case r < 19: // a pull: rows with nothing waiting take the new base (protocol 8.2)
			for {
				pulled, err := s.Pull(ctx, tm.ws, p.member, p.since, v1.MaxPull, nil)
				if err != nil {
					t.Fatal(err)
				}
				for _, row := range pulled.Rows {
					if row.Layer != layer {
						continue
					}
					if _, has := p.pending[row.ID]; !has {
						p.base[row.ID] = row.Seq
						p.deleted[row.ID] = isTrue(row.Deleted)
					}
					p.onSrv[row.ID] = true
				}
				p.since = pulled.Seq
				if !pulled.More {
					break
				}
			}

		default: // a conflict on a value resolved by one who may: the leader, or one of its two sides
			var open []v1.Conflict
			for _, k := range made {
				if k.Kind == merge.KindValue && !k.Resolved && (p.member == tm.lead.Member.ID || k.Kept.By == p.member || k.Lost.By == p.member) {
					open = append(open, k)
				}
			}
			// In the order they came: their ids are random, which would make a seed's run differ from one to the next.
			sort.Slice(open, func(i, j int) bool {
				if open[i].Seq != open[j].Seq {
					return open[i].Seq < open[j].Seq
				}
				return open[i].Row+open[i].Field < open[j].Row+open[j].Field
			})
			if len(open) == 0 {
				continue
			}
			k := open[rng.Intn(len(open))]
			choose := v1.ChooseKept
			if rng.Intn(2) == 0 {
				choose = v1.ChooseLost
			}
			done, res, err := s.ResolveConflict(ctx, tm.ws, p.member, k.ID, choose)
			if err != nil {
				t.Fatalf("step %d: resolve %s: %v", step, k.ID, err)
			}
			resolved++
			made[k.ID] = done
			if res == nil {
				continue
			}
			// Put back as a change of its own, which may itself lose to an edit made since: then it is kept again.
			for _, k2 := range res.Conflicts {
				made[k2.ID] = k2
				kinds[k2.Kind]++
			}
			after, _, err := s.Row(ctx, tm.ws, k.Row)
			if err != nil {
				t.Fatal(err)
			}
			if res.Status == v1.Applied && !sameJSON(after.Fields[k.Field].Value, k.Lost.Value) && !recorded(res.Conflicts, merge.KindValue, k.Field, k.Lost.Value) &&
				!recorded(res.Conflicts, merge.KindDeletedField, k.Field, k.Lost.Value) {
				t.Fatalf("step %d: %s=%s put back by resolving %s vanished", step, k.Field, k.Lost.Value, k.ID)
			}
		}
	}

	// Every conflict made is kept: a pull from the start gives each, as it stands now.
	kept := map[string]v1.Conflict{}
	for since := int64(0); ; {
		pulled, err := s.Pull(ctx, tm.ws, tm.lead.Member.ID, since, v1.MaxPull, nil)
		if err != nil {
			t.Fatal(err)
		}
		for _, k := range pulled.Conflicts {
			kept[k.ID] = k
		}
		since = pulled.Seq
		if !pulled.More {
			break
		}
	}
	for id, k := range made {
		got, ok := kept[id]
		if !ok && k.Kind == merge.KindDeletedField {
			// A pull leaves deleted fields out, and their conflicts with them (protocol 8.2): the row still keeps them.
			_, open, err := s.Row(ctx, tm.ws, k.Row)
			if err != nil {
				t.Fatal(err)
			}
			for _, o := range open {
				if o.ID == id {
					got, ok = o, true
				}
			}
		}
		if !ok || got.Kind != k.Kind || got.Field != k.Field || (k.Lost != nil && (got.Lost == nil || !sameJSON(got.Lost.Value, k.Lost.Value))) {
			t.Fatalf("conflict %s (%s on %s) is not as made in a pull: %+v", id, k.Kind, k.Row, got)
		}
	}
	if pushes < 150 || edits < 500 {
		t.Fatalf("only %d pushes of %d edits: the test did not exercise much", pushes, edits)
	}
	for _, kind := range []string{merge.KindValue, merge.KindDeleteRejected, merge.KindDeleteOverridden, merge.KindDeletedField} {
		if kinds[kind] == 0 {
			t.Errorf("no %s conflict came up; the interleaving is too tame (%v)", kind, kinds)
		}
	}
	if resolved == 0 {
		t.Error("no conflict was resolved")
	}
	t.Logf("%d edits in %d pushes over %d rows; conflicts %v, %d resolved", edits, pushes, rows, kinds, resolved)
}

// sameJSON compares JSON values, ignoring formatting.
func sameJSON(a, b json.RawMessage) bool {
	var x, y any
	if json.Unmarshal(a, &x) != nil || json.Unmarshal(b, &y) != nil {
		return bytes.Equal(a, b)
	}
	ca, _ := json.Marshal(x)
	cb, _ := json.Marshal(y)
	return bytes.Equal(ca, cb)
}

func sortedKeys[V any](m map[string]V) []string {
	keys := make([]string, 0, len(m))
	for k := range m {
		keys = append(keys, k)
	}
	sort.Strings(keys)
	return keys
}
