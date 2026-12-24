package v1test

import (
	"context"
	"encoding/json"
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

// Statistics (protocol 15), and when a row was made (8.2).

// lineOf writes the cells of st in a line each, members by their names.
func lineOf(st v1.TeamStats, names map[string]string) string {
	var out []string
	for _, c := range st.Cells {
		s := fmt.Sprintf("%s %s %s %d", c.Day, names[c.Member], names[c.Layer], c.Rows)
		if c.Value != nil {
			s += " " + string(c.Value)
		}
		if c.Other {
			s += " other"
		}
		if c.Metres != nil {
			s += fmt.Sprintf(" %.1fm", *c.Metres)
		}
		out = append(out, s)
	}
	return strings.Join(out, "\n")
}

func stats(t *testing.T, open Opener) {
	ctx := context.Background()
	c := newClock() // from 2026-11-26 08:00 UTC, four in the afternoon in Beijing
	tm := newTeam(t, open(t, c.Now))
	s, ws, l, a, b := tm.s, tm.ws, tm.lead.Member.ID, tm.a.Member.ID, tm.b.Member.ID
	beijing := time.FixedZone("+08:00", 8*3600)
	const tracks, sites = "11111111-1111-4111-8111-111111111111", "22222222-2222-4222-8222-222222222222"
	names := map[string]string{l: "l", a: "a", b: "b", layerA: "points", tracks: "tracks", sites: "sites"}
	for _, in := range []v1.LayerInput{
		geoPoints(),
		{ID: tracks, Name: "轨迹", GeometryType: "LineString", CRS: "EPSG:4490", Fields: []v1.FieldDef{{ID: "n", Name: "名称", Type: "string"}}},
		{ID: sites, Name: "工地坐标", GeometryType: "MultiLineString", CRS: "EPSG:27700", Fields: []v1.FieldDef{{ID: "n", Name: "名称", Type: "json"}}},
	} {
		if _, err := s.CreateLayer(ctx, ws, l, in); err != nil {
			t.Fatal(in.Name, err)
		}
	}
	n := 0
	push := func(who, layer string, at time.Time, set map[string]string) string {
		t.Helper()
		n++
		edits := map[string]merge.Edit{}
		for k, v := range set {
			edits[k] = edit(v, at)
		}
		if r := pushOne(t, s, ws, who, c.Now(), v1.Change{ID: uuid(7000 + n), Layer: layer, Row: uuid(6000 + n), Set: edits}); r.Status != v1.Applied {
			t.Fatalf("%v: %+v", set, r)
		}
		return uuid(6000 + n)
	}
	// Half past eleven at night and half past midnight in Beijing: one day in UTC, two there.
	night, morning := time.Date(2026, 11, 25, 15, 30, 0, 0, time.UTC), time.Date(2026, 11, 25, 16, 30, 0, 0, time.UTC)
	first := push(a, layerA, night, map[string]string{"f1": `"花岗岩"`})
	push(a, layerA, morning, map[string]string{"f1": `"灰岩"`})
	push(b, layerA, morning, map[string]string{"f1": `"灰岩"`})
	push(b, layerA, morning, map[string]string{"f1": `""`})
	push(b, layerA, morning, map[string]string{"f1": `null`})
	gone := push(b, layerA, morning, map[string]string{"f1": `"灰岩"`})
	back := push(b, layerA, morning, map[string]string{"f1": `"灰岩"`})
	push(a, tracks, morning, map[string]string{"geom": `{"type":"LineString","coordinates":[[115.898,40.004,900],[115.902,40.001,905],[115.905,40.003,911]]}`})
	push(a, tracks, morning, map[string]string{"geom": `null`})
	push(a, tracks, morning, map[string]string{"geom": `{"type":"LineString","coordinates":[[115.9,40],[115.9,95]]}`})
	push(a, sites, morning, map[string]string{"geom": `{"type":"MultiLineString","coordinates":[[[1,1],[2,2]],[[3,3],[4,4]]]}`})
	for i, d := range []struct{ row, value string }{{gone, "true"}, {back, "true"}, {back, "false"}} {
		if r := pushOne(t, s, ws, b, c.Now(), v1.Change{ID: uuid(7100 + i), Layer: layerA, Row: d.row, BaseSeq: 1 << 40, Delete: &merge.Edit{Value: json.RawMessage(d.value), EditedAt: c.Now()}}); r.Status != v1.Applied {
			t.Fatalf("delete %v: %+v", d, r)
		}
	}
	// Changed all over a day later: collected when it was all the same, and by whom.
	c.Advance(24 * time.Hour)
	if r := pushOne(t, s, ws, l, c.Now(), v1.Change{ID: uuid(7200), Layer: layerA, Row: first, BaseSeq: 1 << 40, Set: map[string]merge.Edit{"f1": edit(`"花岗岩"`, c.Now())}}); r.Status != v1.Applied {
		t.Fatalf("change: %+v", r)
	}
	for _, page := range pullAll(t, s, ws, l, 0, 0, nil) {
		for _, r := range page.Rows {
			// The clock moves on a second between the phone's word and the server's.
			if r.ID == first && r.MadeAt.Sub(night).Abs() > 2*time.Second {
				t.Errorf("made at %v, want %v", r.MadeAt, night)
			}
		}
	}

	ask := func(who string, q v1.StatsQuery) v1.TeamStats {
		t.Helper()
		if q.Zone == nil {
			q.Zone = beijing
		}
		st, err := s.Stats(ctx, ws, who, q)
		if err != nil {
			t.Fatal(q, err)
		}
		return st
	}
	same := func(what string, st v1.TeamStats, want ...string) {
		t.Helper()
		if got := lineOf(st, names); got != strings.Join(want, "\n") {
			// Cells of one day come in the order of ids, which are random: compare as sets.
			seen := map[string]bool{}
			for _, x := range strings.Split(got, "\n") {
				seen[x] = true
			}
			ok := len(seen) == len(want)
			for _, x := range want {
				ok = ok && seen[x]
			}
			if !ok {
				t.Errorf("%s:\n%s\nwant\n%s", what, got, strings.Join(want, "\n"))
			}
		}
	}
	all := ask(l, v1.StatsQuery{})
	// 816.1 m on the ground (PROJ); a line off the earth and one in a system not known are counted, not measured.
	same("all", all, "2026-11-25 a points 1", "2026-11-26 a points 1", "2026-11-26 a tracks 3 816.1m", "2026-11-26 a sites 1 0.0m", "2026-11-26 b points 4")
	if all.Unmeasured != 2 || all.Values != 0 {
		t.Errorf("unmeasured %d, values %d", all.Unmeasured, all.Values)
	}
	same("days in UTC", ask(l, v1.StatsQuery{Zone: time.UTC, Layer: layerA}), "2026-11-25 a points 2", "2026-11-25 b points 4")
	same("one day", ask(l, v1.StatsQuery{From: "2026-11-25", To: "2026-11-25"}), "2026-11-25 a points 1")
	same("from a day", ask(l, v1.StatsQuery{From: "2026-11-26", Layer: tracks}), "2026-11-26 a tracks 3 816.1m")
	same("nothing", ask(l, v1.StatsQuery{From: "2026-12-01"}), "")
	rocks := ask(l, v1.StatsQuery{Layer: layerA, Field: "f1"})
	same("by rock", rocks, `2026-11-25 a points 1 "花岗岩"`, `2026-11-26 a points 1 "灰岩"`, `2026-11-26 b points 2 "灰岩"`, `2026-11-26 b points 2 null`)
	if rocks.Values != 2 {
		t.Errorf("%d kinds of rock", rocks.Values)
	}

	// What they may not see is in no number.
	if err := s.SetLayerOverride(ctx, ws, l, layerA, perm.Base, map[string]perm.Level{perm.ViewRows: perm.Own}); err != nil {
		t.Fatal(err)
	}
	if err := s.SetLayerOverride(ctx, ws, l, tracks, perm.Base, map[string]perm.Level{perm.ViewLayer: perm.None}); err != nil {
		t.Fatal(err)
	}
	same("b's view", ask(b, v1.StatsQuery{}), "2026-11-26 b points 4", "2026-11-26 a sites 1 0.0m")
	if v := ask(b, v1.StatsQuery{Layer: layerA, Field: "f1"}); v.Values != 1 {
		t.Errorf("b hears of %d kinds of rock, and has one", v.Values)
	}
	for _, x := range []struct {
		what string
		who  string
		q    v1.StatsQuery
		want error
	}{
		{"a layer hidden", b, v1.StatsQuery{Layer: tracks}, store.ErrNotFound},
		{"no layer", l, v1.StatsQuery{Layer: uuid(1)}, store.ErrNotFound},
		{"no field", l, v1.StatsQuery{Layer: layerA, Field: "nope"}, store.ErrNotFound},
		{"a json field", l, v1.StatsQuery{Layer: sites, Field: "n"}, store.ErrInvalid},
		{"a stranger", "nobody", v1.StatsQuery{}, store.ErrForbidden},
	} {
		x.q.Zone = beijing
		if _, err := s.Stats(ctx, ws, x.who, x.q); !errors.Is(err, x.want) {
			t.Errorf("%s: %v", x.what, err)
		}
	}
}

// A field with more values than can be told apart: the most frequent are,
// the rest are counted together, and none is lost.
func statsManyValues(t *testing.T, open Opener) {
	ctx := context.Background()
	c := newClock()
	tm := newTeam(t, open(t, c.Now))
	s, ws, l := tm.s, tm.ws, tm.lead.Member.ID
	if _, err := s.CreateLayer(ctx, ws, l, geoPoints()); err != nil {
		t.Fatal(err)
	}
	long := strings.Repeat("长", v1.MaxStatsText)
	var changes []v1.Change
	add := func(value string) {
		n := len(changes)
		b, _ := json.Marshal(value)
		changes = append(changes, v1.Change{ID: uuid(8000 + n), Layer: layerA, Row: uuid(9000 + n), Set: map[string]merge.Edit{"f1": edit(string(b), c.Now())}})
	}
	for i := range v1.MaxStatsValues + 10 {
		add(fmt.Sprintf("D%03d", i))
	}
	// Two that begin alike for longer than counts are one, and frequent.
	add(long + "一")
	add(long + "二")
	add("")
	if _, _, err := s.Push(ctx, ws, l, c.Now(), changes); err != nil {
		t.Fatal(err)
	}
	st, err := s.Stats(ctx, ws, l, v1.StatsQuery{Zone: time.UTC, Layer: layerA, Field: "f1"})
	if err != nil {
		t.Fatal(err)
	}
	rows, other, none, longest := 0, 0, 0, 0
	for _, x := range st.Cells {
		rows += x.Rows
		switch {
		case x.Other:
			other += x.Rows
			if string(x.Value) != "null" {
				t.Errorf("the rest have a value: %s", x.Value)
			}
		case string(x.Value) == "null":
			none += x.Rows
		case string(x.Value) == `"`+long+`…"`:
			longest += x.Rows
		}
	}
	if st.Values != v1.MaxStatsValues+11 || len(st.Cells) != v1.MaxStatsValues+2 || rows != len(changes) || other != 11 || none != 1 || longest != 2 {
		t.Errorf("%d values, %d cells, %d rows, %d other, %d none, %d long", st.Values, len(st.Cells), rows, other, none, longest)
	}
}
