package ogc

import (
	"encoding/json"
	"errors"
	"math"
	"net/url"
	"testing"
	"time"

	"github.com/GeoCrew-Dev/GeoCrew/server/internal/geodesy"
)

func shape(t *testing.T, s string) Shape {
	t.Helper()
	g, ok := ParseShape(json.RawMessage(s))
	if !ok {
		t.Fatalf("%s is no geometry", s)
	}
	return g
}

func TestTouches(t *testing.T) {
	box := Box{10, 10, 20, 20}
	const around = `[[0,0],[30,0],[30,30],[0,30],[0,0]]`
	for _, c := range []struct {
		name, g string
		want    bool
	}{
		{"point in", `{"type":"Point","coordinates":[15,15,900]}`, true},
		{"point on the edge", `{"type":"Point","coordinates":[10,20]}`, true},
		{"point out", `{"type":"Point","coordinates":[9.9,15]}`, false},
		{"one of many in", `{"type":"MultiPoint","coordinates":[[0,0],[11,11]]}`, true},
		// The line between two points of a multipoint is no line.
		{"points on either side", `{"type":"MultiPoint","coordinates":[[0,15],[30,15]]}`, false},
		{"line through, no corner in", `{"type":"LineString","coordinates":[[0,15],[30,15]]}`, true},
		{"line past the corner", `{"type":"LineString","coordinates":[[0,12],[12,0]]}`, false},
		{"its box covers, it does not", `{"type":"LineString","coordinates":[[0,0],[0,30],[30,30]]}`, false},
		{"second of two lines", `{"type":"MultiLineString","coordinates":[[[0,0],[1,1]],[[12,30],[12,0]]]}`, true},
		{"between two lines", `{"type":"MultiLineString","coordinates":[[[0,15],[5,15]],[[25,15],[30,15]]]}`, false},
		{"area round it", `{"type":"Polygon","coordinates":[` + around + `]}`, true},
		{"in the hole", `{"type":"Polygon","coordinates":[` + around + `,[[5,5],[5,25],[25,25],[25,5],[5,5]]]}`, false},
		{"over the hole's edge", `{"type":"Polygon","coordinates":[` + around + `,[[5,5],[5,25],[15,25],[15,5],[5,5]]]}`, true},
		{"second of two areas", `{"type":"MultiPolygon","coordinates":[[[[0,0],[1,0],[1,1],[0,0]]],[` + around + `]]}`, true},
		{"two areas beside it", `{"type":"MultiPolygon","coordinates":[[[[0,0],[1,0],[1,30],[0,0]]],[[[28,0],[30,0],[30,30],[28,0]]]]}`, false},
	} {
		if got := shape(t, c.g).Touches(box); got != c.want {
			t.Errorf("%s: %v", c.name, got)
		}
	}
}

func TestParseShape(t *testing.T) {
	for _, bad := range []string{``, `null`, `{"type":"Point","coordinates":[]}`, `{"type":"Point","coordinates":null}`, `{"type":"LineString","coordinates":[]}`, `{"type":"Polygon","coordinates":[[]]}`,
		`{"type":"Point","coordinates":[1]}`, `{"type":"Point","coordinates":"x"}`, `{"type":"GeometryCollection","geometries":[]}`} {
		if g, ok := ParseShape(json.RawMessage(bad)); ok {
			t.Errorf("%s: %+v", bad, g)
		}
	}
	for _, same := range []string{`{"type":"Point","coordinates":[1.5,2,900]}`, `{"type":"MultiPoint","coordinates":[[1,2],[3,4]]}`, `{"type":"LineString","coordinates":[[1,2],[3,4]]}`,
		`{"type":"MultiLineString","coordinates":[[[1,2],[3,4]],[[5,6],[7,8]]]}`, `{"type":"Polygon","coordinates":[[[0,0],[1,0],[1,1],[0,0]]]}`, `{"type":"MultiPolygon","coordinates":[[[[0,0],[1,0],[1,1],[0,0]]],[[[5,5],[6,5],[6,6],[5,5]]]]}`} {
		if b, err := json.Marshal(shape(t, same)); err != nil || string(b) != same {
			t.Errorf("%s comes out as %s %v", same, b, err)
		}
	}
}

func TestRightHanded(t *testing.T) {
	g := shape(t, `{"type":"Polygon","coordinates":[[[0,0],[0,9],[9,9],[9,0],[0,0]],[[1,1],[2,1],[2,2],[1,2],[1,1]]]}`).RightHanded()
	b, _ := json.Marshal(g)
	if want := `{"type":"Polygon","coordinates":[[[0,0],[9,0],[9,9],[0,9],[0,0]],[[1,1],[1,2],[2,2],[2,1],[1,1]]]}`; string(b) != want {
		t.Errorf("%s", b)
	}
}

// The numbers are PROJ's (pyproj, EPSG:4547 to 4490 and to 3857).
func TestSystems(t *testing.T) {
	systems, own := Systems("EPSG:4547")
	if own != epsgURI+"4547" || len(systems) != 5 {
		t.Fatalf("%s %+v", own, systems)
	}
	g := shape(t, `{"type":"Point","coordinates":[547950.585,3386734.415,812.5]}`)
	for uri, want := range map[string][3]float64{
		CRS84:            {114.500000005, 30.600000004, 812.5},
		epsgURI + "4326": {30.600000004, 114.500000005, 812.5},
		epsgURI + "4490": {30.600000004, 114.500000005, 812.5},
		epsgURI + "3857": {12746081.6964, 3580909.7610, 812.5},
		// The northing first, and as it was stored to the last digit.
		epsgURI + "4547": {3386734.415, 547950.585, 812.5},
	} {
		s, ok := Find(systems, uri)
		if !ok {
			t.Errorf("no %s", uri)
			continue
		}
		at, ok := s.Shape(g)
		if !ok {
			t.Fatal(uri)
		}
		p := s.Ordered(at).Parts[0][0][0]
		for i := range want {
			if math.Abs(p[i]-want[i]) > 1.5e-9*math.Max(1, math.Abs(want[i])/1e5) || uri == own && p[i] != want[i] {
				t.Errorf("%s: %v, want %v", uri, p, want)
				break
			}
		}
	}
	if s, own := Systems("EPSG:4490"); len(s) != 4 || own != epsgURI+"4490" {
		t.Errorf("4490: %d %s", len(s), own)
	}
	if s, own := Systems("EPSG:27700"); s != nil || own != "" {
		t.Errorf("27700: %d %s", len(s), own)
	}
	if at, ok := systems[0].Shape(shape(t, `{"type":"Point","coordinates":[3765000,36500000]}`)); ok {
		t.Errorf("easting and northing the wrong way round: %+v", at)
	}
}

func TestParse(t *testing.T) {
	systems, _ := Systems("EPSG:4547")
	props := []Property{{"岩性", "string"}, {"倾角", "integer"}, {"含水", "boolean"}, {"其他", "json"}, {"limit", "string"}, {"时刻", "datetime"}}
	parse := func(q string) (Asked, error) {
		v, err := url.ParseQuery(q)
		if err != nil {
			t.Fatal(err)
		}
		return Parse(v, props, systems)
	}
	for _, q := range []string{"limit=0", "limit=-1", "limit=x", "bbox=1,2,3", "bbox=1,2,3,x", "bbox=1,2,3,NaN", "bbox=", "bbox=1,5,3,4", "crs=EPSG:4326", "bbox-crs=" + epsgURI + "2326", "nope=1", "其他=1", "倾角=陡",
		"含水=是", "datetime=2026-12-24", "datetime=", "datetime=..", "datetime=2026-12-24T00:00:00Z/2026-12-23T00:00:00Z", "f=html", "limit=1&limit=2", "bbox=9,1,3,4&bbox-crs=" + epsgURI + "4547"} {
		var b Bad
		if _, err := parse(q); !errors.As(err, &b) {
			t.Errorf("%s: %v", q, err)
		}
	}
	a, err := parse("limit=99999")
	if err != nil || a.Limit != MaxLimit || a.In.URI != CRS84 || !a.Everything() {
		t.Errorf("%+v %v", a, err)
	}
	made := time.Date(2026, 12, 24, 1, 2, 3, 0, time.UTC)
	values := map[string]string{"岩性": `"花岗岩"`, "倾角": `12`, "含水": `true`, "时刻": `"2026-12-24T09:00:00+08:00"`, "limit": `"x"`}
	point := shape(t, `{"type":"Point","coordinates":[547950.585,3386734.415]}`) // 114.5, 30.6
	for q, want := range map[string]bool{
		"": true, "岩性=花岗岩": true, "岩性=灰岩": false, "倾角=12": true, "倾角=12.0": true, "倾角=13": false, "含水=true": true, "含水=false": false,
		"岩性=花岗岩&倾角=13": false, "时刻=2026-12-24T01:00:00Z": true, "f=json": true,
		"bbox=114,30,115,31": true, "bbox=114,30,0,115,31,10": true, "bbox=115,30,116,31": false,
		"bbox=30,114,31,115&bbox-crs=" + epsgURI + "4326":                 true,
		"bbox=114,30,115,31&bbox-crs=" + epsgURI + "4326":                 false,
		"bbox=3386734,547950,3386735,547951&bbox-crs=" + epsgURI + "4547": true,
		"bbox=170,30,120,31":            true, // from 170° over 180° to 120° east: 114.5° lies in it
		"bbox=170,30,-100,31":           false,
		"datetime=2026-12-24T01:02:03Z": true, "datetime=2026-12-24T09:02:03%2B08:00": true, "datetime=2026-12-24T01:02:04Z": false, "datetime=2026-12-24T00:00:00Z/..": true,
		"datetime=/2026-12-24T00:00:00Z": false, "datetime=2026-12-24T01:02:03Z/2026-12-24T01:02:03Z": true, "datetime=../..": true,
	} {
		a, err := parse(q)
		if err != nil {
			t.Errorf("%s: %v", q, err)
			continue
		}
		value := func(name string) json.RawMessage { return json.RawMessage(values[name]) }
		if got := a.Wants(point, true, made, value); got != want {
			t.Errorf("%s: %v", q, got)
		}
	}
	// What has no place is in no box, and what has no value equals nothing.
	a, _ = parse("bbox=-180,-90,180,90")
	if a.Wants(Shape{}, false, made, nil) {
		t.Error("a row without a geometry lies in a box")
	}
	a, _ = parse("倾角=0")
	if a.Wants(point, true, made, func(string) json.RawMessage { return json.RawMessage("null") }) {
		t.Error("nothing is 0")
	}
}

// The distances are from PROJ and GeographicLib: the nearest of 400000 places
// along each edge, taken from the layer's coordinates one by one.
func TestMetresFrom(t *testing.T) {
	const mine = `[[114,34],[114.1,34],[114.1,34.1],[114,34.1],[114,34]]`
	for _, c := range []struct {
		name, crs, g string
		lon, lat     float64
		want         float64
	}{
		{"a fault 38 km long, from its middle", "EPSG:4547", `{"type":"LineString","coordinates":[[500000,3765000],[538000,3765000]]}`, 114.2, 34.0, 1320.519},
		{"in degrees", "EPSG:4490", `{"type":"LineString","coordinates":[[114,34],[114.4115,34]]}`, 114.2, 34.003, 332.767},
		{"it turns a corner", "EPSG:4547", `{"type":"LineString","coordinates":[[519160,3397700,12],[519160,3407700,9],[529160,3407700,8]]}`, 114.25, 30.75, 4415.773},
		{"a line across the country", "EPSG:4490", `{"type":"LineString","coordinates":[[100,30],[110,40]]}`, 105, 35.2, 14082.03},
		{"in the area", "EPSG:4490", `{"type":"Polygon","coordinates":[` + mine + `]}`, 114.05, 34.05, 0},
		{"on its corner", "EPSG:4490", `{"type":"Polygon","coordinates":[` + mine + `]}`, 114, 34, 0},
		// 0.01 degrees of latitude at 34 N are 1109.2 m.
		{"in its hole", "EPSG:4490", `{"type":"Polygon","coordinates":[` + mine + `,[[114.02,34.04],[114.08,34.04],[114.08,34.08],[114.02,34.08],[114.02,34.04]]]}`, 114.05, 34.05, 1109.2},
		{"in the second area", "EPSG:4490", `{"type":"MultiPolygon","coordinates":[[[[10,10],[11,10],[11,11],[10,10]]],[` + mine + `]]}`, 114.05, 34.05, 0},
		{"under it", "EPSG:4490", `{"type":"Polygon","coordinates":[` + mine + `]}`, 114.05, 33.99, 1109.2},
		// No line between the points.
		{"points on either side", "EPSG:4490", `{"type":"MultiPoint","coordinates":[[114.05,33.99],[114.05,34.02]]}`, 114.05, 34, 1109.2},
		{"over the 180th meridian", "EPSG:4326", `{"type":"Point","coordinates":[-179.99,0]}`, 179.99, 0, 2226.39},
		{"one corner off the earth", "EPSG:4490", `{"type":"LineString","coordinates":[[114.05,33.99],[114,3000],[114,20]]}`, 114.05, 34, 1109.2},
	} {
		got, ok := shape(t, c.g).MetresFrom(geodesy.Degrees(c.crs), c.lon, c.lat)
		if !ok || math.Abs(got-c.want) > 0.1+c.want*1e-5 {
			t.Errorf("%s: %v %v, want %v", c.name, got, ok, c.want)
		}
	}
	if got, ok := shape(t, `{"type":"Point","coordinates":[1,3000]}`).MetresFrom(geodesy.Degrees("EPSG:4490"), 1, 1); ok {
		t.Errorf("a point off the earth: %v", got)
	}
}
