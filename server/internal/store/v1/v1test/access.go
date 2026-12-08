package v1test

import (
	"context"
	"testing"
	"time"

	"github.com/GeoCrew-Dev/GeoCrew/server/internal/merge"
	"github.com/GeoCrew-Dev/GeoCrew/server/internal/perm"
	v1 "github.com/GeoCrew-Dev/GeoCrew/server/internal/store/v1"
)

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
