package api

import (
	"context"
	"encoding/json"
	"errors"
	"math"
	"slices"
	"strconv"
	"strings"
	"time"

	"github.com/GeoCrew-Dev/GeoCrew/server/internal/geodesy"
	"github.com/GeoCrew-Dev/GeoCrew/server/internal/mcp"
	"github.com/GeoCrew-Dev/GeoCrew/server/internal/ogc"
	"github.com/GeoCrew-Dev/GeoCrew/server/internal/perm"
	"github.com/GeoCrew-Dev/GeoCrew/server/internal/store"
	v1 "github.com/GeoCrew-Dev/GeoCrew/server/internal/store/v1"
)

// Finding features for an AI tool (protocol v1 18.4).

const (
	mostFound  = 100   // features in one answer
	mostOffset = 10000 // how far back they are paged
	longText   = 300   // characters of a value in a list
)

// saysOf is a field's value as text, as people read it; "" for none.
func saysOf(raw json.RawMessage) string {
	var s string
	if json.Unmarshal(raw, &s) == nil {
		return s
	}
	if len(raw) == 0 || string(raw) == "null" {
		return ""
	}
	return string(raw)
}

func numberOf(s string) (float64, bool) {
	n, err := strconv.ParseFloat(strings.TrimSpace(s), 64)
	return n, err == nil && !math.IsNaN(n) && !math.IsInf(n, 0)
}

type condition struct {
	Field string          `json:"field"`
	Is    string          `json:"is"`
	Value json.RawMessage `json:"value"`
}

// test makes a condition a function of a row's value.
func (c condition) test(f v1.FieldDef, zone *time.Location) (func(raw json.RawMessage) bool, error) {
	want := strings.TrimSpace(saysOf(c.Value))
	switch c.Is {
	case "empty":
		return func(raw json.RawMessage) bool { return strings.TrimSpace(saysOf(raw)) == "" }, nil
	case "not_empty":
		return func(raw json.RawMessage) bool { return strings.TrimSpace(saysOf(raw)) != "" }, nil
	}
	if want == "" {
		return nil, mcp.BadArgs("a condition with %q needs a value", c.Is)
	}
	if c.Is == "contains" {
		want = strings.ToLower(want)
		return func(raw json.RawMessage) bool { return strings.Contains(strings.ToLower(saysOf(raw)), want) }, nil
	}
	holds, ok := map[string]func(n int) bool{
		"=": func(n int) bool { return n == 0 }, "!=": func(n int) bool { return n != 0 },
		"<": func(n int) bool { return n < 0 }, "<=": func(n int) bool { return n <= 0 },
		">": func(n int) bool { return n > 0 }, ">=": func(n int) bool { return n >= 0 },
	}[c.Is]
	if !ok {
		return nil, mcp.BadArgs("is is one of =, !=, <, <=, >, >=, contains, empty, not_empty")
	}
	same := c.Is == "=" || c.Is == "!="
	// compare says how a value stands to want; false when it cannot be told.
	var compare func(s string) (int, bool)
	number, isNumber := numberOf(want)
	switch {
	case f.Type == "date" || f.Type == "datetime":
		day, notDay := time.ParseInLocation(time.DateOnly, want, zone)
		at, notTime := time.Parse(time.RFC3339, want)
		if notDay != nil && notTime != nil {
			return nil, mcp.BadArgs("%s is a date: compare it with a day such as 2026-12-24 or a time such as 2026-12-24T08:00:00+08:00", f.Name)
		}
		compare = func(s string) (int, bool) {
			t, err := time.Parse(time.RFC3339, s)
			if err != nil {
				if t, err = time.ParseInLocation(time.DateOnly, s, zone); err != nil {
					return 0, false
				}
			}
			if notDay == nil { // the whole of that day is the day
				return strings.Compare(t.In(zone).Format(time.DateOnly), day.Format(time.DateOnly)), true
			}
			return t.Compare(at), true
		}
	case f.Type == "integer" || f.Type == "real" || !same:
		if !isNumber {
			return nil, mcp.BadArgs("compare %s with a number, not %q", f.Name, want)
		}
		compare = func(s string) (int, bool) {
			n, ok := numberOf(s)
			switch {
			case !ok:
				return 0, false
			case n < number:
				return -1, true
			case n > number:
				return 1, true
			}
			return 0, true
		}
	default:
		compare = func(s string) (int, bool) { return strings.Compare(strings.TrimSpace(s), want), true }
	}
	return func(raw json.RawMessage) bool {
		n, ok := compare(saysOf(raw))
		if !ok {
			return c.Is == "!=" // nothing there is not that
		}
		return holds(n)
	}, nil
}

// valuesOf are a row's values by the names of their fields, without the empty
// ones; long text is cut to most characters unless that is 0.
func valuesOf(l v1.Layer, r v1.Row, most int) map[string]any {
	out := map[string]any{}
	for _, f := range l.Fields {
		raw := r.Fields[f.ID].Value
		if len(raw) == 0 || string(raw) == "null" {
			continue
		}
		name := f.Name
		if _, taken := out[name]; taken {
			name += " (" + f.ID + ")"
		}
		out[name] = raw
		if s := saysOf(raw); most > 0 && len(s) > most {
			if cut := clip(s, most); cut != s {
				out[name] = cut
			}
		}
	}
	return out
}

func round(n float64, digits int) float64 {
	p := math.Pow10(digits)
	return math.Round(n*p) / p
}

func (t mcpTeam) findFeatures() mcp.Tool {
	return mcp.Tool{Name: "find_features", Title: "查要素",
		Description: "Features of one layer that meet every condition, with their values, who collected them and when, and where they are (lon, lat; the first point of a line or area). The newest first, or the nearest with near, which counts to the nearest part of a line or area and is 0 metres inside an area. matched is how many there are in all: page with offset. Long text is cut; get_feature gives all of it. For counts use statistics.",
		InputSchema: schema(`"layer":{"type":"string"},`+
			`"where":{"type":"array","description":"all must hold; numbers written as text compare as numbers","items":{"type":"object","properties":{"field":{"type":"string"},"is":{"type":"string","enum":["=","!=","<","<=",">",">=","contains","empty","not_empty"]},"value":{"type":["string","number","boolean"]}},"required":["field","is"]}},`+
			`"text":{"type":"string","description":"found in any field"},"person":{"type":"string","description":"nickname of who collected it"},`+
			`"from":{"type":"string","description":"first day it was collected, e.g. 2026-12-01"},"to":{"type":"string","description":"last day, inclusive"},`+tzSchema+`,`+
			`"near":{"type":"object","properties":{"lon":{"type":"number"},"lat":{"type":"number"},"metres":{"type":"number"}},"required":["lon","lat","metres"]},`+
			`"limit":{"type":"integer","default":20,"maximum":100},"offset":{"type":"integer","default":0}`, "layer"),
		Call: t.find}
}

type found struct {
	row      v1.Row
	metres   float64
	lon, lat float64
	placed   bool
}

func (t mcpTeam) find(ctx context.Context, raw json.RawMessage) (any, error) {
	a, err := args[struct {
		Layer, Text, Person, From, To, TZ string
		Where                             []condition
		Near                              *struct{ Lon, Lat, Metres float64 }
		Limit, Offset                     int
	}](raw)
	if err != nil {
		return nil, err
	}
	l, acc, err := t.layer(ctx, a.Layer)
	if err != nil {
		return nil, err
	}
	days, err := span(a.From, a.To, a.TZ)
	if err != nil {
		return nil, err
	}
	people, err := t.people(ctx)
	if err != nil {
		return nil, err
	}
	who := ""
	if a.Person != "" {
		if who, err = people.find(a.Person); err != nil {
			return nil, err
		}
	}
	type check struct {
		field string
		holds func(json.RawMessage) bool
	}
	checks := []check{}
	for _, c := range a.Where {
		f, err := fieldNamed(l, c.Field)
		if err != nil {
			return nil, err
		}
		holds, err := c.test(f, days.Zone)
		if err != nil {
			return nil, err
		}
		checks = append(checks, check{f.ID, holds})
	}
	place := geodesy.Degrees(l.CRS)
	if n := a.Near; n != nil {
		switch {
		case l.GeometryType == "None":
			return nil, mcp.BadArgs("%s has no places: near cannot be used", layerName(l))
		case place == nil:
			return nil, mcp.BadArgs("the server does not know the coordinate system of %s (%s): near cannot be used", layerName(l), l.CRS)
		case math.Abs(n.Lon) > 180 || math.Abs(n.Lat) > 90 || !(n.Metres > 0):
			return nil, mcp.BadArgs("near is a longitude, a latitude and how many metres around")
		}
	}
	if a.Offset < 0 || a.Offset > mostOffset {
		return nil, mcp.BadArgs("offset is 0 to %d: narrow the conditions instead", mostOffset)
	}
	limit := clampLimit(a.Limit, 20, mostFound)
	most := a.Offset + limit
	order := func(x, y found) int {
		if a.Near != nil && x.metres != y.metres {
			if x.metres < y.metres {
				return -1
			}
			return 1
		}
		if c := y.row.MadeAt.Compare(x.row.MadeAt); c != 0 {
			return c
		}
		return strings.Compare(x.row.ID, y.row.ID)
	}
	text := strings.ToLower(strings.TrimSpace(a.Text))
	hits, matched := []found{}, 0
	whose, err := t.s.V1.TakeRows(ctx, t.ws, t.me.ID, l.ID, func(r v1.Row) error {
		if who != "" && r.Owner != who {
			return nil
		}
		if day := r.MadeAt.In(days.Zone).Format(time.DateOnly); days.From != "" && day < days.From || days.To != "" && day > days.To {
			return nil
		}
		for _, c := range checks {
			if !c.holds(r.Fields[c.field].Value) {
				return nil
			}
		}
		if text != "" && !slices.ContainsFunc(l.Fields, func(f v1.FieldDef) bool {
			return strings.Contains(strings.ToLower(saysOf(r.Fields[f.ID].Value)), text)
		}) {
			return nil
		}
		h := found{row: r}
		h.lon, h.lat, h.placed = placeOf(r.Fields["geom"].Value, place)
		if a.Near != nil {
			g, ok := ogc.ParseShape(r.Fields["geom"].Value)
			if !ok {
				return nil
			}
			if h.metres, ok = g.MetresFrom(place, a.Near.Lon, a.Near.Lat); !ok || !(h.metres <= a.Near.Metres) {
				return nil
			}
		}
		matched++
		// Only the best ones are kept while a big layer goes by.
		if hits = append(hits, h); len(hits) >= 2*most+1000 {
			slices.SortFunc(hits, order)
			hits = slices.Clone(hits[:most])
		}
		return nil
	})
	if err != nil {
		return nil, notThere(err)
	}
	slices.SortFunc(hits, order)
	features := []map[string]any{}
	for i := a.Offset; i < len(hits) && i < most; i++ {
		h := hits[i]
		out := map[string]any{"id": h.row.ID, "by": people.name(h.row.Owner), "at": h.row.MadeAt.In(days.Zone).Format(time.RFC3339), "values": valuesOf(l, h.row, longText)}
		if h.placed {
			out["lon"], out["lat"] = round(h.lon, 7), round(h.lat, 7)
		}
		if a.Near != nil {
			out["metres"] = round(h.metres, 1)
		}
		features = append(features, out)
	}
	res := map[string]any{"layer": layerName(l), "matched": matched, "features": features}
	if why := t.limited(acc, l.ID, whose); why != "" {
		res["limited"] = why
	}
	if l.GeometryType != "None" && place == nil {
		res["note"] = "the server does not know the coordinate system of this layer (" + l.CRS + "): no lon and lat are given"
	}
	return res, nil
}

// notThere tells the model of a missing thing, rather than of a failure.
func notThere(err error) error {
	if errors.Is(err, store.ErrNotFound) {
		return mcp.ErrNotFound
	}
	return err
}

// seen is a feature the maker of the link sees, and its layer.
func (t mcpTeam) seen(ctx context.Context, id string) (v1.Row, int, v1.Layer, perm.Workspace, error) {
	r, conflicts, err := t.s.V1.Row(ctx, t.ws, id)
	if err != nil {
		return r, 0, v1.Layer{}, perm.Workspace{}, notThere(err)
	}
	layers, acc, err := t.layers(ctx)
	if err != nil {
		return r, 0, v1.Layer{}, acc, err
	}
	i := slices.IndexFunc(layers, func(l v1.Layer) bool { return l.ID == r.Layer })
	if i < 0 || r.Deleted != nil && string(r.Deleted.Value) == "true" || !acc.CanSeeRow(t.me.ID, r.Layer, r.Owner) {
		return r, 0, v1.Layer{}, acc, mcp.ErrNotFound
	}
	return r, len(conflicts), layers[i], acc, nil
}

func (t mcpTeam) getFeature() mcp.Tool {
	return mcp.Tool{Name: "get_feature", Title: "一条要素", InputSchema: schema(`"id":{"type":"string","description":"from find_features"}`, "id"),
		Description: "All of one feature: its layer, values, who collected it and when, its geometry in the layer's coordinate system, where it is in degrees, the names and types of its files (photos, recordings), and whether it passed review.",
		Call: func(ctx context.Context, raw json.RawMessage) (any, error) {
			a, err := args[struct{ ID string }](raw)
			if err != nil {
				return nil, err
			}
			r, conflicts, l, acc, err := t.seen(ctx, a.ID)
			if err != nil {
				return nil, err
			}
			if whose := v1.Takes(acc, t.me.ID, l.ID); whose == perm.None || whose == perm.Own && r.Owner != t.me.ID {
				return nil, mcp.BadArgs("this feature is not given: %s", t.limited(acc, l.ID, whose))
			}
			people, err := t.people(ctx)
			if err != nil {
				return nil, err
			}
			files, err := t.s.V1.RowFiles(ctx, t.ws, r.ID)
			if err != nil {
				return nil, err
			}
			listed := []map[string]any{}
			for _, f := range files {
				listed = append(listed, map[string]any{"name": f.Name, "type": f.Type})
			}
			out := map[string]any{"id": r.ID, "layer": layerName(l), "by": people.name(r.Owner), "at": r.MadeAt.UTC().Format(time.RFC3339), "values": valuesOf(l, r, 0), "files": listed}
			if g := r.Fields["geom"].Value; len(g) > 0 && string(g) != "null" {
				out["geometry"], out["crs"] = g, l.CRS
				if lon, lat, ok := placeOf(g, geodesy.Degrees(l.CRS)); ok {
					out["lon"], out["lat"] = round(lon, 7), round(lat, 7)
				} else {
					out["note"] = "the server does not know the coordinate system of this layer: no lon and lat are given"
				}
			}
			if conflicts > 0 {
				out["conflicts"] = conflicts // values two people changed at once, to be settled in the app
			}
			review, err := t.s.V1.RowReview(ctx, t.ws, l.ID, r.ID)
			if err != nil {
				return nil, err
			}
			if review != nil {
				says := map[string]any{"state": review.State}
				if v := review.Verdict; v != nil {
					says["last"] = map[string]any{"state": v.State, "note": v.Note, "by": people.name(v.By), "at": v.At.UTC().Format(time.RFC3339)}
				}
				out["review"] = says
			}
			return out, nil
		}}
}
