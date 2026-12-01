package v1test

import (
	"context"
	"errors"
	"strings"
	"testing"
	"time"

	"github.com/GeoCrew-Dev/GeoCrew/server/internal/merge"
	"github.com/GeoCrew-Dev/GeoCrew/server/internal/perm"
	"github.com/GeoCrew-Dev/GeoCrew/server/internal/store"
	v1 "github.com/GeoCrew-Dev/GeoCrew/server/internal/store/v1"
)

// archivedWrites: while a workspace is archived, rows, layers and uploads are
// refused, and reading goes on (protocol 5.1); reopened, writing works again.
func archivedWrites(t *testing.T, open Opener) {
	ctx := context.Background()
	tm := newTeam(t, open(t, clock()))
	s, l, a := tm.s, tm.lead.Member.ID, tm.a.Member.ID
	t0 := time.Date(2026, 11, 26, 7, 0, 0, 0, time.UTC)
	if _, err := s.CreateLayer(ctx, tm.ws, l, geoPoints()); err != nil {
		t.Fatal(err)
	}
	if r := pushOne(t, s, tm.ws, a, t0, v1.Change{ID: uuid(900), Layer: layerA, Row: uuid(901),
		Set: map[string]merge.Edit{"f1": edit(`"v"`, t0)}}); r.Status != v1.Applied {
		t.Fatalf("push before archiving: %+v", r)
	}
	yes, no := true, false
	if _, err := s.UpdateWorkspace(ctx, tm.ws, l, v1.WorkspaceUpdate{Archived: &yes}); err != nil {
		t.Fatal(err)
	}

	if r := pushOne(t, s, tm.ws, a, t0, v1.Change{ID: uuid(902), Layer: layerA, Row: uuid(903),
		Set: map[string]merge.Edit{"f1": edit(`"w"`, t0)}}); r.Status != v1.Rejected || r.Error != v1.RejectArchived {
		t.Fatalf("push while archived: %+v", r)
	}
	other := geoPoints()
	other.ID = layerB
	if _, err := s.CreateLayer(ctx, tm.ws, l, other); !errors.Is(err, store.ErrArchived) {
		t.Fatalf("create a layer while archived: %v", err)
	}
	if _, _, err := s.StartUpload(ctx, tm.ws, a, strings.Repeat("ab", 32), 3, "image/jpeg"); !errors.Is(err, store.ErrArchived) {
		t.Fatalf("upload while archived: %v", err)
	}
	if p, err := s.Pull(ctx, tm.ws, a, 0, 0, nil); err != nil || len(p.Rows) != 1 || p.Rows[0].ID != uuid(901) {
		t.Fatalf("pull while archived: %v %+v", err, p)
	}

	if _, err := s.UpdateWorkspace(ctx, tm.ws, l, v1.WorkspaceUpdate{Archived: &no}); err != nil {
		t.Fatal(err)
	}
	if r := pushOne(t, s, tm.ws, a, t0, v1.Change{ID: uuid(904), Layer: layerA, Row: uuid(903),
		Set: map[string]merge.Edit{"f1": edit(`"w"`, t0)}}); r.Status != v1.Applied {
		t.Fatalf("push after reopening: %+v", r)
	}
}

// backfillAfterAccess: rows a member could not see come back, with their old
// seq, when the member pulls a layer from 0 after its access widened (protocol
// 8.2 layers, 10.4).
func backfillAfterAccess(t *testing.T, open Opener) {
	ctx := context.Background()
	tm := newTeam(t, open(t, clock()))
	s, l, a, b := tm.s, tm.lead.Member.ID, tm.a.Member.ID, tm.b.Member.ID
	t0 := time.Date(2026, 11, 26, 7, 0, 0, 0, time.UTC)
	if _, err := s.CreateLayer(ctx, tm.ws, l, geoPoints()); err != nil {
		t.Fatal(err)
	}
	other := geoPoints()
	other.ID = layerB
	if _, err := s.CreateLayer(ctx, tm.ws, l, other); err != nil {
		t.Fatal(err)
	}
	// Layer B is the leader's alone; on layer A each member sees only their own rows.
	if err := s.SetLayerOverride(ctx, tm.ws, l, layerB, perm.Base, map[string]perm.Level{perm.ViewLayer: perm.None}); err != nil {
		t.Fatal(err)
	}
	if err := s.SetLayerOverride(ctx, tm.ws, l, layerA, perm.Base, map[string]perm.Level{perm.ViewRows: perm.Own}); err != nil {
		t.Fatal(err)
	}
	for i, c := range []struct{ who, layer string }{{l, layerB}, {l, layerB}, {a, layerA}, {b, layerA}} {
		if r := pushOne(t, s, tm.ws, c.who, t0, v1.Change{ID: uuid(910 + i), Layer: c.layer, Row: uuid(920 + i),
			Set: map[string]merge.Edit{"f1": edit(`"v"`, t0)}}); r.Status != v1.Applied {
			t.Fatalf("push %d: %+v", i, r)
		}
	}
	before, err := s.Pull(ctx, tm.ws, a, 0, 0, nil)
	if err != nil || len(before.Rows) != 1 || before.Rows[0].ID != uuid(922) {
		t.Fatalf("a before: %v %+v", err, before.Rows)
	}

	// Widened: layer B for everyone, and every row on layer A.
	if err := s.SetLayerOverride(ctx, tm.ws, l, layerB, perm.Base, map[string]perm.Level{perm.ViewLayer: perm.All}); err != nil {
		t.Fatal(err)
	}
	if err := s.SetLayerOverride(ctx, tm.ws, l, layerA, perm.Base, map[string]perm.Level{perm.ViewRows: perm.All}); err != nil {
		t.Fatal(err)
	}
	if p, _ := s.Pull(ctx, tm.ws, a, 0, 0, []string{layerB}); countLayer(p.Rows, layerB) != 2 || len(p.Rows) != 2 {
		t.Fatalf("backfill of layer B: %+v", p.Rows)
	}
	if p, _ := s.Pull(ctx, tm.ws, a, 0, 0, []string{layerA}); countLayer(p.Rows, layerA) != 2 || len(p.Rows) != 2 {
		t.Fatalf("backfill of layer A: %+v", p.Rows)
	}
	// The old rows keep their seq, so a pull from where a stood does not bring them.
	if p, _ := s.Pull(ctx, tm.ws, a, before.Seq, 0, nil); len(p.Rows) != 0 {
		t.Fatalf("old rows in an incremental pull: %+v", p.Rows)
	}
}

// badChanges: a change that does not fit is rejected on its own (protocol
// 8.1): the rest of the batch is applied, and nothing of the bad one stays.
func badChanges(t *testing.T, open Opener) {
	ctx := context.Background()
	tm := newTeam(t, open(t, clock()))
	s, l, a := tm.s, tm.lead.Member.ID, tm.a.Member.ID
	t0 := time.Date(2026, 11, 26, 7, 0, 0, 0, time.UTC)
	if _, err := s.CreateLayer(ctx, tm.ws, l, geoPoints()); err != nil {
		t.Fatal(err)
	}
	table := geoPoints()
	table.ID, table.Name, table.GeometryType = layerB, "样品表", "None"
	if _, err := s.CreateLayer(ctx, tm.ws, l, table); err != nil {
		t.Fatal(err)
	}
	row := uuid(950)
	if r := pushOne(t, s, tm.ws, a, t0, v1.Change{ID: uuid(951), Layer: layerA, Row: row,
		Set: map[string]merge.Edit{"f1": edit(`"灰岩"`, t0)}}); r.Status != v1.Applied {
		t.Fatalf("first push: %+v", r)
	}
	for i, bad := range []v1.Change{
		{ID: uuid(952), Layer: layerA, Row: "ABCDEF00-0000-4000-8000-000000000953", Set: map[string]merge.Edit{"f1": edit(`"x"`, t0)}},
		{ID: uuid(954), Layer: layerB, Row: row, Set: map[string]merge.Edit{"f1": edit(`"x"`, t0)}},
		{ID: uuid(955), Layer: layerB, Row: uuid(956), Set: map[string]merge.Edit{"geom": edit(`{"type":"Point","coordinates":[1,2]}`, t0)}},
		{ID: uuid(957), Layer: layerA, Row: uuid(958), Set: map[string]merge.Edit{"f1": edit(`{"a":`, t0)}},
	} {
		if r := pushOne(t, s, tm.ws, a, t0, bad); r.Status != v1.Rejected || r.Error != v1.RejectInvalidValue || r.Message == "" {
			t.Fatalf("bad change %d: %+v", i, r)
		}
	}
	for _, id := range []string{uuid(956), uuid(958)} {
		if _, _, err := s.Row(ctx, tm.ws, id); !errors.Is(err, store.ErrNotFound) {
			t.Fatalf("a rejected new row was written: %s %v", id, err)
		}
	}

	// One bad change in a batch leaves the others alone.
	res, _, err := s.Push(ctx, tm.ws, a, t0, []v1.Change{
		{ID: uuid(960), Layer: layerA, Row: uuid(961), Set: map[string]merge.Edit{"f2": edit(`3`, t0)}},
		{ID: uuid(962), Layer: layerA, Row: uuid(963), Set: map[string]merge.Edit{"f2": edit(`3.5`, t0)}},
		{ID: uuid(964), Layer: layerB, Row: uuid(965), Set: map[string]merge.Edit{"f1": edit(`"S-01"`, t0)}},
	})
	if err != nil || len(res) != 3 {
		t.Fatalf("batch: %v %+v", err, res)
	}
	if res[0].Status != v1.Applied || res[1].Status != v1.Rejected || res[1].Error != v1.RejectInvalidValue || res[2].Status != v1.Applied {
		t.Fatalf("batch results: %+v", res)
	}
	if _, _, err := s.Row(ctx, tm.ws, uuid(963)); !errors.Is(err, store.ErrNotFound) {
		t.Fatalf("the rejected row was written: %v", err)
	}

	// The same change id sent again after a rejection is checked again, not
	// answered as a duplicate: nothing of it was kept.
	if r := pushOne(t, s, tm.ws, a, t0, v1.Change{ID: uuid(962), Layer: layerA, Row: uuid(963),
		Set: map[string]merge.Edit{"f2": edit(`4`, t0)}}); r.Status != v1.Applied {
		t.Fatalf("resent after a rejection: %+v", r)
	}
}

// layerDefaultsBumpAccess: changing a role's layer_defaults changes what its
// members may do on every layer, so their access_version goes up even when
// no layer has an override (protocol 4.4, 5.7).
func layerDefaultsBumpAccess(t *testing.T, open Opener) {
	ctx := context.Background()
	tm := newTeam(t, open(t, clock()))
	s, l, a, b := tm.s, tm.lead.Member.ID, tm.a.Member.ID, tm.b.Member.ID
	role, err := s.CreateRole(ctx, tm.ws, l, "采样员", 1, nil, nil)
	if err != nil {
		t.Fatal(err)
	}
	if _, err := s.SetMemberRoles(ctx, tm.ws, l, a, []string{role.ID}); err != nil {
		t.Fatal(err)
	}
	before := tm.versions(t)
	role, err = s.UpdateRole(ctx, tm.ws, l, role.ID, v1.RoleUpdate{LayerDefaults: map[string]perm.Level{perm.EditRows: perm.None}}, role.Version)
	if err != nil {
		t.Fatal(err)
	}
	got := tm.bumped(t, before)
	if !got[a] || got[b] {
		t.Fatalf("bumped %v: want only the role's member %s", got, a)
	}
	// Setting the same defaults again changes nothing.
	before = tm.versions(t)
	if _, err := s.UpdateRole(ctx, tm.ws, l, role.ID, v1.RoleUpdate{LayerDefaults: map[string]perm.Level{perm.EditRows: perm.None}}, role.Version); err != nil {
		t.Fatal(err)
	}
	if got := tm.bumped(t, before); got[a] || got[b] {
		t.Fatalf("no change, but bumped %v", got)
	}
}
