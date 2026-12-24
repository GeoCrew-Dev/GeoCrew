package ogc

import (
	"math"

	"github.com/GeoCrew-Dev/GeoCrew/server/internal/geodesy"
)

const (
	nearStep  = 2000 // metres between the places a long edge is followed at
	nearSteps = 500  // at most, of one edge
	degree    = 111320.0
)

// MetresFrom is how far a place in degrees is from the nearest of s, whose
// coordinates place takes to degrees: from its lines and edges themselves,
// not only their corners, and 0 inside an area. False when nothing of s is on
// the earth.
func (s Shape) MetresFrom(place geodesy.Place, lon, lat float64) (float64, bool) {
	type spot struct{ lon, lat, x, y float64 }
	// Flat round the place asked about: enough to tell which is nearest.
	at := func(x, y float64) (spot, bool) {
		o, a, ok := place(x, y)
		if !ok || math.IsNaN(o+a) {
			return spot{}, false
		}
		return spot{o, a, math.Remainder(o-lon, 360) * degree * math.Cos((a+lat)/2*math.Pi/180), (a - lat) * degree}, true
	}
	best, near := math.Inf(1), spot{}
	try := func(p, q spot) {
		dx, dy := q.x-p.x, q.y-p.y
		t := 0.0
		if long := dx*dx + dy*dy; long > 0 {
			t = math.Max(0, math.Min(1, -(p.x*dx+p.y*dy)/long))
		}
		if d := math.Hypot(p.x+t*dx, p.y+t*dy); d < best {
			best, near = d, spot{lon: p.lon + t*math.Remainder(q.lon-p.lon, 360), lat: p.lat + t*(q.lat-p.lat)}
		}
	}
	lines := s.Type != "Point" && s.Type != "MultiPoint"
	for _, area := range s.Parts {
		around, whole := 0, s.area()
		for _, ring := range area {
			var last spot
			joined := false // whether last is the corner before
			for k, c := range ring {
				p, ok := at(c[0], c[1])
				if !ok {
					joined, whole = false, false
					continue
				}
				try(p, p)
				if joined && lines {
					// An edge is straight in the layer's own coordinates: a long one is bent here.
					from := ring[k-1]
					n := int(math.Max(1, math.Min(nearSteps, math.Ceil(math.Hypot(p.x-last.x, p.y-last.y)/nearStep))))
					a := last
					for i := 1; i <= n; i++ {
						b := p
						if i < n {
							t := float64(i) / float64(n)
							if b, ok = at(from[0]+t*(c[0]-from[0]), from[1]+t*(c[1]-from[1])); !ok {
								continue
							}
						}
						try(a, b)
						if (a.y > 0) != (b.y > 0) && a.x-a.y*(b.x-a.x)/(b.y-a.y) > 0 {
							around++
						}
						a = b
					}
				}
				last, joined = p, true
			}
		}
		if whole && around%2 == 1 {
			return 0, true
		}
	}
	if math.IsInf(best, 1) {
		return 0, false
	}
	return geodesy.Distance(lon, lat, near.lon, near.lat), true
}
