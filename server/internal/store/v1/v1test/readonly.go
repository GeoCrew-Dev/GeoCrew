package v1test

import (
	"context"
	"errors"
	"testing"
	"time"

	"github.com/GeoCrew-Dev/GeoCrew/server/internal/merge"
	"github.com/GeoCrew-Dev/GeoCrew/server/internal/perm"
	"github.com/GeoCrew-Dev/GeoCrew/server/internal/store"
	v1 "github.com/GeoCrew-Dev/GeoCrew/server/internal/store/v1"
)

// A role's layer defaults (protocol 4.4, 5.4): the read-only preset takes
// editing away on every layer, layers made after it too, while its own
// override on a layer beats its default; the base role cannot carry them.
func readOnlyRole(t *testing.T, open Opener) {
	ctx := context.Background()
	tm := newTeam(t, open(t, clock()))
	s, l, a, b := tm.s, tm.lead.Member.ID, tm.a.Member.ID, tm.b.Member.ID
	t0 := time.Date(2026, 11, 29, 8, 0, 0, 0, time.UTC)
	readOnly := map[string]perm.Level{perm.EditRows: perm.None, perm.DeleteRows: perm.None}

	if _, err := s.CreateRole(ctx, tm.ws, a, "只读", 1, nil, readOnly); !errors.Is(err, store.ErrForbidden) {
		t.Fatalf("a member makes roles: %v", err)
	}
	for _, bad := range []map[string]perm.Level{{perm.ExportData: perm.None}, {perm.ViewRows: perm.None}, {perm.EditRows: perm.Team}} {
		if _, err := s.CreateRole(ctx, tm.ws, l, "只读", 1, nil, bad); !errors.Is(err, store.ErrInvalid) {
			t.Fatalf("defaults %v: %v", bad, err)
		}
	}
	role, err := s.CreateRole(ctx, tm.ws, l, "只读", 1, nil, readOnly)
	if err != nil || role.LayerDefaults[perm.EditRows] != perm.None || len(role.LayerDefaults) != 2 {
		t.Fatalf("read-only role: %v %+v", err, role)
	}
	if roles, _ := s.Roles(ctx, tm.ws); func() bool {
		for _, r := range roles {
			if r.ID == role.ID {
				return len(r.LayerDefaults) != 2
			}
		}
		return true
	}() {
		t.Fatalf("roles do not tell the defaults: %+v", roles)
	}
	if _, err := s.SetMemberRoles(ctx, tm.ws, l, a, []string{role.ID}); err != nil {
		t.Fatal(err)
	}
	// A layer made after the role: read-only already.
	if _, err := s.CreateLayer(ctx, tm.ws, l, geoPoints()); err != nil {
		t.Fatal(err)
	}
	if r := pushOne(t, s, tm.ws, a, t0, v1.Change{ID: uuid(8101), Layer: layerA, Row: uuid(8102), Set: map[string]merge.Edit{"f2": edit(`1`, t0)}}); r.Status != v1.Rejected || r.Error != v1.RejectForbidden {
		t.Fatalf("a read-only member adds a row: %+v", r)
	}
	if r := pushOne(t, s, tm.ws, b, t0, v1.Change{ID: uuid(8103), Layer: layerA, Row: uuid(8104), Set: map[string]merge.Edit{"f2": edit(`2`, t0)}}); r.Status != v1.Applied {
		t.Fatalf("another member adds a row: %+v", r)
	}
	acc, err := s.Access(ctx, tm.ws)
	if err != nil || acc.Level(a, perm.EditRows, layerA) != perm.None || acc.Level(a, perm.EditRows, "") == perm.None || !acc.CanSeeRow(a, layerA, b) {
		t.Fatalf("read-only access: %v", err)
	}

	// The role's own override on the layer beats its default.
	if err := s.SetLayerOverride(ctx, tm.ws, l, layerA, role.ID, map[string]perm.Level{perm.EditRows: perm.Own}); err != nil {
		t.Fatal(err)
	}
	if r := pushOne(t, s, tm.ws, a, t0, v1.Change{ID: uuid(8105), Layer: layerA, Row: uuid(8106), Set: map[string]merge.Edit{"f2": edit(`3`, t0)}}); r.Status != v1.Applied {
		t.Fatalf("an override on the layer for the role: %+v", r)
	}

	// The base role carries none; clearing a role's brings editing back.
	base := func() v1.Role {
		roles, _ := s.Roles(ctx, tm.ws)
		for _, r := range roles {
			if r.ID == perm.Base {
				return r
			}
		}
		t.Fatal("no base role")
		return v1.Role{}
	}()
	if _, err := s.UpdateRole(ctx, tm.ws, l, perm.Base, v1.RoleUpdate{LayerDefaults: readOnly}, base.Version); !errors.Is(err, store.ErrInvalid) {
		t.Fatalf("defaults on the base role: %v", err)
	}
	if err := s.SetLayerOverride(ctx, tm.ws, l, layerA, role.ID, nil); err != nil {
		t.Fatal(err)
	}
	cleared, err := s.UpdateRole(ctx, tm.ws, l, role.ID, v1.RoleUpdate{LayerDefaults: map[string]perm.Level{}}, role.Version)
	if err != nil || len(cleared.LayerDefaults) != 0 {
		t.Fatalf("clear the defaults: %v %+v", err, cleared)
	}
	if acc, _ := s.Access(ctx, tm.ws); acc.Level(a, perm.EditRows, layerA) == perm.None {
		t.Fatal("editing did not come back")
	}
}
