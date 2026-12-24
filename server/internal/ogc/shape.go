// Package ogc has the parts of OGC API - Features (protocol v1 section 17)
// that need no database and no HTTP: geometries, boxes, coordinate systems
// and what a request asks for.
package ogc

import (
	"encoding/json"
	"math"
)

// Shape is a GeoJSON geometry, however simple, as areas of rings of
// positions: a point is one position, a line one ring.
type Shape struct {
	Type  string
	Parts [][][][]float64
}

// ParseShape reads a geometry; false for none, for an empty one and for one
// that is not a kind of layer (protocol v1 7.1).
func ParseShape(raw json.RawMessage) (Shape, bool) {
	var g struct {
		Type        string          `json:"type"`
		Coordinates json.RawMessage `json:"coordinates"`
	}
	if len(raw) == 0 || json.Unmarshal(raw, &g) != nil {
		return Shape{}, false
	}
	s := Shape{Type: g.Type}
	var err error
	switch g.Type {
	case "Point":
		var c []float64
		err = json.Unmarshal(g.Coordinates, &c)
		s.Parts = [][][][]float64{{{c}}}
	case "MultiPoint", "LineString":
		var c [][]float64
		err = json.Unmarshal(g.Coordinates, &c)
		s.Parts = [][][][]float64{{c}}
	case "MultiLineString", "Polygon":
		var c [][][]float64
		err = json.Unmarshal(g.Coordinates, &c)
		s.Parts = [][][][]float64{c}
	case "MultiPolygon":
		err = json.Unmarshal(g.Coordinates, &s.Parts)
	default:
		return Shape{}, false
	}
	n := 0
	for _, area := range s.Parts {
		for _, ring := range area {
			for _, p := range ring {
				if len(p) < 2 {
					return Shape{}, false
				}
				n++
			}
		}
	}
	return s, err == nil && n > 0
}

// MarshalJSON writes it as GeoJSON again.
func (s Shape) MarshalJSON() ([]byte, error) {
	var c any = s.Parts
	switch s.Type {
	case "Point":
		c = s.Parts[0][0][0]
	case "MultiPoint", "LineString":
		c = s.Parts[0][0]
	case "MultiLineString", "Polygon":
		c = s.Parts[0]
	}
	return json.Marshal(struct {
		Type        string `json:"type"`
		Coordinates any    `json:"coordinates"`
	}{s.Type, c})
}

// Moved is s with every position taken through move, heights kept; false if
// one of them has no place there.
func (s Shape) Moved(move func(x, y float64) (float64, float64, bool)) (Shape, bool) {
	out := Shape{Type: s.Type, Parts: make([][][][]float64, len(s.Parts))}
	for i, area := range s.Parts {
		out.Parts[i] = make([][][]float64, len(area))
		for j, ring := range area {
			out.Parts[i][j] = make([][]float64, len(ring))
			for k, p := range ring {
				x, y, ok := move(p[0], p[1])
				if !ok || math.IsNaN(x+y) || math.IsInf(x+y, 0) {
					return Shape{}, false
				}
				q := []float64{x, y}
				if len(p) > 2 {
					q = append(q, p[2])
				}
				out.Parts[i][j][k] = q
			}
		}
	}
	return out, true
}

func (s Shape) area() bool { return s.Type == "Polygon" || s.Type == "MultiPolygon" }

// RightHanded turns the outlines of areas against the clock and their holes
// with it, as RFC 7946 has them.
func (s Shape) RightHanded() Shape {
	if !s.area() {
		return s
	}
	for _, area := range s.Parts {
		for i, ring := range area {
			if len(ring) == 0 {
				continue
			}
			twice := 0.0
			for k := range ring {
				p, q, o := ring[k], ring[(k+1)%len(ring)], ring[0]
				twice += (p[0]-o[0])*(q[1]-o[1]) - (q[0]-o[0])*(p[1]-o[1])
			}
			if twice != 0 && (twice > 0) != (i == 0) {
				for a, b := 0, len(ring)-1; a < b; a, b = a+1, b-1 {
					ring[a], ring[b] = ring[b], ring[a]
				}
			}
		}
	}
	return s
}

// Box is an area between two values of x and two of y, its edges with it.
type Box struct{ MinX, MinY, MaxX, MaxY float64 }

// NoBox is what a box of nothing begins as.
func NoBox() Box { return Box{math.Inf(1), math.Inf(1), math.Inf(-1), math.Inf(-1)} }

// Empty is true while nothing was added.
func (b Box) Empty() bool { return b.MinX > b.MaxX }

// Add widens b to hold s.
func (b *Box) Add(s Shape) {
	for _, area := range s.Parts {
		for _, ring := range area {
			for _, p := range ring {
				b.MinX, b.MinY = math.Min(b.MinX, p[0]), math.Min(b.MinY, p[1])
				b.MaxX, b.MaxY = math.Max(b.MaxX, p[0]), math.Max(b.MaxY, p[1])
			}
		}
	}
}

func (b Box) holds(x, y float64) bool {
	return x >= b.MinX && x <= b.MaxX && y >= b.MinY && y <= b.MaxY
}

// crosses reports whether the piece of line from p to q touches b.
func (b Box) crosses(p, q []float64) bool {
	from, to := 0.0, 1.0
	for i, edge := range [2][2]float64{{b.MinX, b.MaxX}, {b.MinY, b.MaxY}} {
		d := q[i] - p[i]
		if d == 0 {
			if p[i] < edge[0] || p[i] > edge[1] {
				return false
			}
			continue
		}
		in, out := (edge[0]-p[i])/d, (edge[1]-p[i])/d
		if in > out {
			in, out = out, in
		}
		from, to = math.Max(from, in), math.Min(to, out)
	}
	return from <= to
}

// Touches reports whether any of s lies in b: its lines and areas
// themselves, not the box round them.
func (s Shape) Touches(b Box) bool {
	lines := s.Type != "Point" && s.Type != "MultiPoint"
	for _, area := range s.Parts {
		around := 0 // edges to the right of the box's corner
		for _, ring := range area {
			for k, p := range ring {
				if b.holds(p[0], p[1]) {
					return true
				}
				if !lines || k == 0 {
					continue
				}
				q := ring[k-1]
				if b.crosses(q, p) {
					return true
				}
				if (q[1] > b.MinY) != (p[1] > b.MinY) && b.MinX < (p[0]-q[0])*(b.MinY-q[1])/(p[1]-q[1])+q[0] {
					around++
				}
			}
		}
		if s.area() && around%2 == 1 {
			return true // the box lies wholly inside, and in no hole
		}
	}
	return false
}
