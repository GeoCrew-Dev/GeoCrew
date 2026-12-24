package v1test

import (
	"context"
	"encoding/json"
	"errors"
	"regexp"
	"slices"
	"strings"
	"testing"
	"time"

	"github.com/GeoCrew-Dev/GeoCrew/server/internal/merge"
	"github.com/GeoCrew-Dev/GeoCrew/server/internal/perm"
	"github.com/GeoCrew-Dev/GeoCrew/server/internal/store"
	v1 "github.com/GeoCrew-Dev/GeoCrew/server/internal/store/v1"
)

// Tokens for desktop GIS (protocol 17.1): made with export_data, told once,
// one's own to see and end, and gone with their member.
func ogcTokens(t *testing.T, open Opener) {
	ctx := context.Background()
	c := newClock()
	tm := newTeam(t, open(t, c.Now))
	s, ws, l, a, b := tm.s, tm.ws, tm.lead.Member.ID, tm.a.Member.ID, tm.b.Member.ID
	if _, _, err := s.CreateOGCToken(ctx, ws, a, "  "); !errors.Is(err, store.ErrInvalid) {
		t.Errorf("no name: %v", err)
	}
	if _, _, err := s.CreateOGCToken(ctx, ws, "nobody", "QGIS"); !errors.Is(err, store.ErrForbidden) {
		t.Errorf("a stranger: %v", err)
	}
	made, token, err := s.CreateOGCToken(ctx, ws, a, " 办公室的 QGIS ")
	if err != nil || made.Name != "办公室的 QGIS" || made.Member != a || made.LastUsedAt != nil || made.CreatedAt.IsZero() {
		t.Fatalf("%+v %v", made, err)
	}
	if !regexp.MustCompile(`^[A-HJ-NP-Z2-9]{20}$`).MatchString(token) {
		t.Errorf("token %q", token)
	}
	typed := strings.ToLower(token[:5] + "-" + token[5:10] + " - " + token[10:])
	w, m, err := s.AuthenticateOGC(ctx, typed)
	if err != nil || w.ID != ws || m.ID != a || m.Nickname != "a" {
		t.Fatalf("%+v %+v %v", w, m, err)
	}
	// One kind of token does not do for the other.
	if tm.works(t, token) {
		t.Error("a read-only token signs a phone in")
	}
	for _, bad := range []string{"", "-", tm.a.Token, token[1:], token + "A"} {
		if _, _, err := s.AuthenticateOGC(ctx, bad); !errors.Is(err, store.ErrUnauthorized) {
			t.Errorf("%q: %v", bad, err)
		}
	}
	other, _, err := s.CreateOGCToken(ctx, ws, b, "b")
	if err != nil {
		t.Fatal(err)
	}
	names := func(who string) string {
		t.Helper()
		list, err := s.OGCTokens(ctx, ws, who)
		if err != nil {
			t.Fatal(err)
		}
		var out []string
		for _, x := range list {
			if x.ID == made.ID && (x.LastUsedAt == nil || x.LastUsedAt.Second() != 0 || c.Now().Sub(*x.LastUsedAt) > 2*time.Minute) {
				t.Errorf("last used: %v", x.LastUsedAt)
			}
			out = append(out, x.Name)
		}
		return strings.Join(out, ",")
	}
	if got := names(a) + "|" + names(b) + "|" + names(l); got != "办公室的 QGIS|b|办公室的 QGIS,b" {
		t.Errorf("lists: %s", got)
	}
	if err := s.RevokeOGCToken(ctx, ws, a, other.ID); !errors.Is(err, store.ErrNotFound) {
		t.Errorf("ending someone else's: %v", err)
	}
	if err := s.RevokeOGCToken(ctx, ws, l, made.ID); err != nil {
		t.Fatalf("the leader ends it: %v", err)
	}
	if _, _, err := s.AuthenticateOGC(ctx, token); !errors.Is(err, store.ErrUnauthorized) {
		t.Errorf("an ended one still reads: %v", err)
	}
	if err := s.RevokeOGCToken(ctx, ws, l, made.ID); !errors.Is(err, store.ErrNotFound) {
		t.Errorf("ended twice: %v", err)
	}
	log, err := s.Audit(ctx, ws, l, 0, 10)
	if err != nil {
		t.Fatal(err)
	}
	var actions []string
	for _, x := range log {
		if strings.HasSuffix(x.Action, "ogc_token") {
			actions = append(actions, x.Action)
			if strings.Contains(string(mustJSON(t, x.Detail)), token) {
				t.Error("the token is in the log")
			}
		}
	}
	if !slices.Equal(actions, []string{v1.AuditRevokeOGCToken, v1.AuditCreateOGCToken, v1.AuditCreateOGCToken}) {
		t.Errorf("log: %v", actions)
	}

	var last string
	for i := 0; i < v1.MaxOGCTokens; i++ {
		if _, last, err = s.CreateOGCToken(ctx, ws, a, "n"); err != nil {
			t.Fatal(i, err)
		}
	}
	if _, _, err := s.CreateOGCToken(ctx, ws, a, "one more"); !errors.Is(err, v1.ErrTooMany) {
		t.Errorf("past the most: %v", err)
	}
	// Whoever leaves takes no token along, and may not export makes none.
	if err := s.RemoveMember(ctx, ws, a, a); err != nil {
		t.Fatal(err)
	}
	if _, _, err := s.AuthenticateOGC(ctx, last); !errors.Is(err, store.ErrUnauthorized) {
		t.Errorf("one who left still reads: %v", err)
	}
	roles, err := s.Roles(ctx, ws)
	if err != nil {
		t.Fatal(err)
	}
	perms := roles[0].Permissions
	perms[perm.ExportData] = perm.None
	if _, err := s.UpdateRole(ctx, ws, l, perm.Base, v1.RoleUpdate{Permissions: perms}, roles[0].Version); err != nil {
		t.Fatal(err)
	}
	if _, _, err := s.CreateOGCToken(ctx, ws, b, "b2"); !errors.Is(err, store.ErrForbidden) {
		t.Errorf("without export_data: %v", err)
	}
	if _, err := s.OGCLayers(ctx, ws, b); !errors.Is(err, store.ErrForbidden) {
		t.Errorf("layers without export_data: %v", err)
	}
	yes := true
	if _, err := s.UpdateWorkspace(ctx, ws, l, v1.WorkspaceUpdate{Archived: &yes}); err != nil {
		t.Fatal(err)
	}
	if _, _, err := s.CreateOGCToken(ctx, ws, l, "late"); !errors.Is(err, store.ErrArchived) {
		t.Errorf("once dissolved: %v", err)
	}
}

func mustJSON(t *testing.T, v any) []byte {
	t.Helper()
	b, err := json.Marshal(v)
	if err != nil {
		t.Fatal(err)
	}
	return b
}

// What a token reads (protocol 17.3): what its member may take away, no
// more, whether listed, counted or asked for by id.
func ogcRows(t *testing.T, open Opener) {
	ctx := context.Background()
	c := newClock()
	tm := newTeam(t, open(t, c.Now))
	s, ws, l, a, b := tm.s, tm.ws, tm.lead.Member.ID, tm.a.Member.ID, tm.b.Member.ID
	in := geoPoints()
	if _, err := s.CreateLayer(ctx, ws, l, in); err != nil {
		t.Fatal(err)
	}
	const other = "11111111-1111-4111-8111-111111111111"
	in.ID, in.Name = other, "别的"
	if _, err := s.CreateLayer(ctx, ws, l, in); err != nil {
		t.Fatal(err)
	}
	n := 0
	push := func(who, layer string, ch v1.Change) string {
		t.Helper()
		n++
		if ch.Row == "" {
			ch.Row = uuid(6000 + n)
		}
		ch.ID, ch.Layer = uuid(7000+n), layer
		if r := pushOne(t, s, ws, who, c.Now(), ch); r.Status != v1.Applied {
			t.Fatalf("%+v", r)
		}
		return ch.Row
	}
	made := func(v string) v1.Change {
		return v1.Change{Set: map[string]merge.Edit{"f1": edit(v, c.Now()), "geom": edit(`{"type":"Point","coordinates":[115,40]}`, c.Now())}}
	}
	first, second, theirs := push(a, layerA, made(`"a1"`)), push(a, layerA, made(`"a2"`)), push(b, layerA, made(`"b1"`))
	push(b, other, made(`"elsewhere"`))
	gone := push(a, layerA, made(`"gone"`))
	push(a, layerA, v1.Change{Row: gone, BaseSeq: 1 << 40, Delete: &merge.Edit{Value: json.RawMessage("true"), EditedAt: c.Now()}})
	back := push(a, layerA, made(`"back"`))
	for _, v := range []string{"true", "false"} {
		push(a, layerA, v1.Change{Row: back, BaseSeq: 1 << 40, Delete: &merge.Edit{Value: json.RawMessage(v), EditedAt: c.Now()}})
	}
	layer := func(who, id string) (v1.OGCLayer, bool) {
		t.Helper()
		ls, err := s.OGCLayers(ctx, ws, who)
		if err != nil {
			t.Fatal(err)
		}
		i := slices.IndexFunc(ls, func(l v1.OGCLayer) bool { return l.ID == id })
		if i < 0 {
			return v1.OGCLayer{}, false
		}
		return ls[i], true
	}
	read := func(who string) []string {
		t.Helper()
		x, ok := layer(who, layerA)
		if !ok {
			return nil
		}
		var out []string
		for _, batch := range []int{1, 2, 100} { // however few are read at a time
			var ids []string
			if err := s.OGCRows(ctx, ws, x, "", batch, func(r v1.Row) (bool, error) {
				ids = append(ids, r.ID)
				if r.MadeAt.IsZero() || r.Fields["geom"].Value == nil {
					t.Errorf("%+v", r)
				}
				return true, nil
			}); err != nil {
				t.Fatal(err)
			}
			if out != nil && !slices.Equal(out, ids) {
				t.Errorf("batches of %d: %v, before %v", batch, ids, out)
			}
			out = ids
		}
		if n, err := s.OGCCount(ctx, ws, x); err != nil || n != len(out) {
			t.Errorf("count %d %v, read %d", n, err, len(out))
		}
		for _, id := range []string{first, second, theirs, back, gone} {
			_, err := s.OGCRow(ctx, ws, x, id)
			if want := slices.Contains(out, id); want != (err == nil) || !want && !errors.Is(err, store.ErrNotFound) {
				t.Errorf("%s by id: %v, listed %v", id, err, want)
			}
		}
		return out
	}
	all, own := []string{first, second, theirs, back}, []string{first, second, back}
	slices.Sort(all)
	slices.Sort(own)
	for _, x := range []struct {
		who  string
		set  map[string]perm.Level
		want []string
	}{
		{a, nil, all},
		{a, map[string]perm.Level{perm.ViewRows: perm.Own}, own},
		// Seen on the phone, but not to be kept after leaving: not to be taken out either.
		{a, map[string]perm.Level{perm.KeepRows: perm.Team}, own},
		{a, map[string]perm.Level{perm.KeepRows: perm.Own}, own},
		{a, map[string]perm.Level{perm.KeepRows: perm.None}, nil},
		{a, map[string]perm.Level{perm.ViewLayer: perm.None}, nil},
		{l, map[string]perm.Level{perm.ViewLayer: perm.None}, all},
	} {
		if err := s.SetLayerOverride(ctx, ws, l, layerA, perm.Base, x.set); err != nil {
			t.Fatal(x.set, err)
		}
		if got := read(x.who); !slices.Equal(got, x.want) {
			t.Errorf("%v: %v, want %v", x.set, got, x.want)
		}
	}
	if err := s.SetLayerOverride(ctx, ws, l, layerA, perm.Base, nil); err != nil {
		t.Fatal(err)
	}
	// It stops when told, and goes on after the one named.
	x, _ := layer(l, layerA)
	var ids []string
	if err := s.OGCRows(ctx, ws, x, all[0], 2, func(r v1.Row) (bool, error) { ids = append(ids, r.ID); return len(ids) < 2, nil }); err != nil || !slices.Equal(ids, all[1:3]) {
		t.Errorf("two after the first: %v %v", ids, err)
	}
	before, err := s.OGCSeq(ctx, ws, x)
	if err != nil {
		t.Fatal(err)
	}
	// Only what changed after a seq.
	since := func(seq int64) int {
		t.Helper()
		x, n := x, 0
		x.Since = seq
		if err := s.OGCRows(ctx, ws, x, "", 2, func(v1.Row) (bool, error) { n++; return true, nil }); err != nil {
			t.Fatal(err)
		}
		return n
	}
	if n, none := since(before-1), since(before); n != 1 || none != 0 {
		t.Errorf("%d rows since the last change but one, %d since the last", n, none)
	}
	y, _ := layer(l, other)
	if there, err := s.OGCSeq(ctx, ws, y); err != nil || there >= before {
		t.Errorf("seq of the other layer: %d %v, of this %d", there, err, before)
	}
	push(a, layerA, v1.Change{Row: second, BaseSeq: 1 << 40, Delete: &merge.Edit{Value: json.RawMessage("true"), EditedAt: c.Now()}})
	if after, err := s.OGCSeq(ctx, ws, x); err != nil || after <= before {
		t.Errorf("a delete leaves the seq at %d (%d before) %v", after, before, err)
	}
	if _, err := s.DeleteLayer(ctx, ws, l, layerA); err != nil {
		t.Fatal(err)
	}
	if _, ok := layer(l, layerA); ok {
		t.Error("a deleted layer is listed")
	}
}
