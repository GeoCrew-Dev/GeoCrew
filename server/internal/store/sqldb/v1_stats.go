package sqldb

import (
	"context"
	"encoding/json"
	"math"
	"sort"
	"strings"
	"time"
	"unicode/utf8"

	"github.com/GeoCrew-Dev/GeoCrew/server/internal/geodesy"
	"github.com/GeoCrew-Dev/GeoCrew/server/internal/merge"
	"github.com/GeoCrew-Dev/GeoCrew/server/internal/perm"
	"github.com/GeoCrew-Dev/GeoCrew/server/internal/store"
	v1 "github.com/GeoCrew-Dev/GeoCrew/server/internal/store/v1"
)

// Statistics (protocol v1 section 15). The rows are read one after the other
// and only counted, so the memory taken goes with the cells, not the rows;
// and a page of them at a time, as SQLite answers no one else meanwhile.

const statsPage = 5000

type statsKey struct{ day, member, layer, value string }

type statsSum struct {
	rows   int
	metres float64
}

func (v *V1) Stats(ctx context.Context, workspaceID, actor string, q v1.StatsQuery) (v1.TeamStats, error) {
	acc, err := v.Access(ctx, workspaceID)
	if err != nil {
		return v1.TeamStats{}, err
	}
	if !isMember(acc, actor) {
		return v1.TeamStats{}, store.ErrForbidden
	}
	layers, err := v.layerMap(ctx, v.d.db, workspaceID)
	if err != nil {
		return v1.TeamStats{}, err
	}
	sees := func(id string) bool {
		l, ok := layers[id]
		return ok && !isDeleted(l) && acc.Level(actor, perm.ViewLayer, id) > perm.None
	}
	if q.Layer != "" && !sees(q.Layer) {
		return v1.TeamStats{}, store.ErrNotFound
	}
	if q.Field != "" {
		typ := ""
		for _, f := range layers[q.Layer].Fields {
			if f.ID == q.Field {
				typ = f.Type
			}
		}
		switch typ {
		case "":
			return v1.TeamStats{}, store.ErrNotFound
		case "json":
			return v1.TeamStats{}, store.ErrInvalid
		}
	}
	// What is needed of each layer: whether only the actor's own rows count, and how its lines are measured.
	type look struct {
		own, lines bool
		measure    geodesy.Measure
	}
	looks := map[string]look{}
	var whole []any // layers whose rows are read with their fields
	for id, l := range layers {
		if !sees(id) || q.Layer != "" && id != q.Layer {
			continue
		}
		k := look{own: acc.Level(actor, perm.ViewRows, id) != perm.All, lines: l.GeometryType == "LineString" || l.GeometryType == "MultiLineString"}
		if k.lines {
			k.measure = geodesy.Lines(l.CRS)
		}
		if k.lines || q.Field != "" {
			whole = append(whole, id)
		}
		looks[id] = k
	}
	fields := `CASE WHEN made_at = '' THEN fields ELSE '' END`
	if len(whole) > 0 {
		fields = `CASE WHEN made_at = '' OR layer_id IN (` + strings.TrimSuffix(strings.Repeat("?,", len(whole)), ",") + `) THEN fields ELSE '' END`
	}
	query, args := `SELECT id, layer_id, owner, made_at, `+fields+` FROM v1_rows
		WHERE workspace_id = ? AND (deleted = '' OR deleted LIKE ?)`, append(whole, workspaceID, `%"value":false%`)
	if q.Layer != "" {
		query, args = query+` AND layer_id = ?`, append(args, q.Layer)
	}
	query += ` AND id > ? ORDER BY id LIMIT ?`
	out := v1.TeamStats{}
	sums := map[statsKey]*statsSum{}
	perValue := map[string]int{}
	count := func(layer, owner, made, body string) error {
		k, ok := looks[layer]
		if !ok || k.own && owner != actor {
			return nil
		}
		var fields map[string]merge.Field
		if body != "" {
			if err := json.Unmarshal([]byte(body), &fields); err != nil {
				return err
			}
		}
		at := parseTime(made)
		if made == "" {
			at = earliest(fields)
		}
		day := at.In(q.Zone).Format(time.DateOnly)
		if q.From != "" && day < q.From || q.To != "" && day > q.To {
			return nil
		}
		key := statsKey{day: day, member: owner, layer: layer}
		if q.Field != "" {
			key.value = statsValue(fields[q.Field].Value)
			perValue[key.value]++
		}
		s := sums[key]
		if s == nil {
			s = &statsSum{}
			sums[key] = s
		}
		s.rows++
		if k.lines {
			metres, ok := lengthOf(fields["geom"].Value, k.measure)
			if !ok {
				out.Unmeasured++
			}
			s.metres += metres
		}
		return nil
	}
	for last, n := "", statsPage; n == statsPage; {
		if n, last, err = v.statsPage(ctx, query, append(args[:len(args):len(args)], last, statsPage), last, count); err != nil {
			return v1.TeamStats{}, err
		}
	}
	const none = "null"
	other := map[string]bool{}
	if q.Field != "" {
		var values []string
		for x := range perValue {
			if x != none {
				values = append(values, x)
			}
		}
		out.Values = len(values)
		if len(values) > v1.MaxStatsValues {
			sort.Slice(values, func(i, j int) bool {
				if a, b := perValue[values[i]], perValue[values[j]]; a != b {
					return a > b
				}
				return values[i] < values[j]
			})
			for _, x := range values[v1.MaxStatsValues:] {
				other[x] = true
			}
		}
	}
	cells := map[statsKey]*v1.StatsCell{}
	for k, s := range sums {
		rest := other[k.value]
		if rest {
			k.value = "" // no value is written so: they are JSON
		}
		c := cells[k]
		if c == nil {
			c = &v1.StatsCell{Day: k.day, Member: k.member, Layer: k.layer, Other: rest}
			if q.Field != "" {
				c.Value = json.RawMessage(none)
				if !rest {
					c.Value = json.RawMessage(k.value)
				}
			}
			if looks[k.layer].lines {
				c.Metres = new(float64)
			}
			cells[k] = c
		}
		c.Rows += s.rows
		if c.Metres != nil {
			*c.Metres += s.metres
		}
	}
	out.Cells = make([]v1.StatsCell, 0, len(cells))
	for _, c := range cells {
		if c.Metres != nil {
			*c.Metres = math.Round(*c.Metres*10) / 10
		}
		out.Cells = append(out.Cells, *c)
	}
	sort.Slice(out.Cells, func(i, j int) bool {
		a, b := out.Cells[i], out.Cells[j]
		switch {
		case a.Day != b.Day:
			return a.Day < b.Day
		case a.Member != b.Member:
			return a.Member < b.Member
		case a.Layer != b.Layer:
			return a.Layer < b.Layer
		case a.Other != b.Other:
			return b.Other
		}
		return string(a.Value) < string(b.Value)
	})
	return out, nil
}

// statsPage hands the rows of one page to count: how many there were, and the
// id of the last.
func (v *V1) statsPage(ctx context.Context, query string, args []any, last string, count func(layer, owner, made, body string) error) (int, string, error) {
	rows, err := v.d.db.QueryContext(ctx, query, args...)
	if err != nil {
		return 0, last, err
	}
	defer rows.Close()
	n := 0
	for rows.Next() {
		var layer, owner, made, body string
		if err := rows.Scan(&last, &layer, &owner, &made, &body); err != nil {
			return n, last, err
		}
		if err := count(layer, owner, made, body); err != nil {
			return n, last, err
		}
		n++
	}
	return n, last, rows.Err()
}

// statsValue is a field's value as statistics tell values apart: compact
// JSON, with 12 and 12.0 the same, no text the same as none, and a long text
// cut short.
func statsValue(raw json.RawMessage) string {
	var x any
	if json.Unmarshal(raw, &x) != nil || x == nil || x == "" {
		return "null"
	}
	if s, ok := x.(string); ok && utf8.RuneCountInString(s) > v1.MaxStatsText {
		x = string([]rune(s)[:v1.MaxStatsText]) + "…"
	}
	b, err := json.Marshal(x)
	if err != nil {
		return "null"
	}
	return string(b)
}

// lengthOf is the length in metres of a line or several (GeoJSON): 0 for no
// geometry, false where it cannot be measured.
func lengthOf(raw json.RawMessage, measure geodesy.Measure) (float64, bool) {
	var g struct {
		Type        string          `json:"type"`
		Coordinates json.RawMessage `json:"coordinates"`
	}
	if len(raw) == 0 || json.Unmarshal(raw, &g) != nil || g.Type == "" {
		return 0, true
	}
	if measure == nil {
		return 0, false
	}
	lines := make([][][]float64, 1)
	to := any(&lines[0])
	if g.Type == "MultiLineString" {
		to = &lines
	}
	if json.Unmarshal(g.Coordinates, to) != nil {
		return 0, false
	}
	total := 0.0
	for _, l := range lines {
		d, ok := measure(l)
		if !ok {
			return 0, false
		}
		total += d
	}
	return total, true
}
