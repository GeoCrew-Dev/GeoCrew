package sqldb

import "testing"

func TestValidGeometry(t *testing.T) {
	sq := `[[0,0],[1,0],[1,1],[0,0]]`
	for _, c := range []struct {
		name, layer, geom string
		ok                bool
	}{
		{"point", "Point", `{"type":"Point","coordinates":[114.1,30.2]}`, true},
		{"point with height", "Point", `{"type":"Point","coordinates":[114.1,30.2,856.2]}`, true},
		{"point of one number", "Point", `{"type":"Point","coordinates":[114.1]}`, false},
		{"point of four numbers", "Point", `{"type":"Point","coordinates":[1,2,3,4]}`, false},
		{"point as text", "Point", `{"type":"Point","coordinates":["114.1","30.2"]}`, false},
		{"no coordinates", "Point", `{"type":"Point"}`, false},
		{"wrong type for the layer", "Point", `{"type":"LineString","coordinates":[[0,0],[1,1]]}`, false},
		{"not an object", "Point", `[114.1,30.2]`, false},
		{"not JSON", "Point", `{"type":`, false},
		{"line", "LineString", `{"type":"LineString","coordinates":[[0,0],[1,1]]}`, true},
		{"line of one position", "LineString", `{"type":"LineString","coordinates":[[0,0]]}`, false},
		{"line with a bad position", "LineString", `{"type":"LineString","coordinates":[[0,0],[1]]}`, false},
		{"multipoint of one", "MultiPoint", `{"type":"MultiPoint","coordinates":[[0,0]]}`, true},
		{"empty multipoint", "MultiPoint", `{"type":"MultiPoint","coordinates":[]}`, false},
		{"polygon", "Polygon", `{"type":"Polygon","coordinates":[` + sq + `]}`, true},
		{"polygon with a hole", "Polygon", `{"type":"Polygon","coordinates":[` + sq + `,` + sq + `]}`, true},
		{"polygon ring of three", "Polygon", `{"type":"Polygon","coordinates":[[[0,0],[1,0],[0,0]]]}`, false},
		{"polygon with no ring", "Polygon", `{"type":"Polygon","coordinates":[]}`, false},
		{"multiline", "MultiLineString", `{"type":"MultiLineString","coordinates":[[[0,0],[1,1]],[[2,2],[3,3]]]}`, true},
		{"multiline with a short part", "MultiLineString", `{"type":"MultiLineString","coordinates":[[[0,0],[1,1]],[[2,2]]]}`, false},
		{"multipolygon", "MultiPolygon", `{"type":"MultiPolygon","coordinates":[[` + sq + `],[` + sq + `]]}`, true},
		{"empty multipolygon", "MultiPolygon", `{"type":"MultiPolygon","coordinates":[]}`, false},
		{"multipolygon with an empty part", "MultiPolygon", `{"type":"MultiPolygon","coordinates":[[]]}`, false},
		{"collections are not a layer type", "GeometryCollection", `{"type":"GeometryCollection","geometries":[]}`, false},
		{"huge number", "Point", `{"type":"Point","coordinates":[1e400,0]}`, false},
	} {
		if got := validGeometry(c.layer, []byte(c.geom)); got != c.ok {
			t.Errorf("%s: got %v", c.name, got)
		}
	}
}
