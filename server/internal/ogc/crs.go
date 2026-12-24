package ogc

import (
	"math"
	"strconv"

	"github.com/GeoCrew-Dev/GeoCrew/server/internal/geodesy"
)

// CRS84 is the coordinate system features come in unless asked otherwise.
const CRS84 = "http://www.opengis.net/def/crs/OGC/1.3/CRS84"

const epsgURI = "http://www.opengis.net/def/crs/EPSG/0/"

type move = func(x, y float64) (float64, float64, bool)

// System is a coordinate system features can be had in: how a position goes
// there from the layer's own, east first, and whether the system has north
// first.
type System struct {
	URI        string
	from       move
	northFirst bool
	degrees    bool
}

// Systems are those the features of a layer in crs can be had in, CRS84
// first and the layer's own last; own is its URI, "" when it is written as
// WKT. None when the server cannot convert from crs.
func Systems(crs string) (systems []System, own string) {
	place := geodesy.Degrees(crs)
	if place == nil {
		return nil, ""
	}
	code := geodesy.Code(crs)
	toDegrees := move(place)
	if code != 4326 && code != 4490 {
		// To a tenth of a millimetre: past that there is only noise.
		toDegrees = func(x, y float64) (float64, float64, bool) {
			lon, lat, ok := place(x, y)
			return math.Round(lon*1e9) / 1e9, math.Round(lat*1e9) / 1e9, ok
		}
	}
	systems = []System{
		{URI: CRS84, from: toDegrees, degrees: true},
		{URI: epsgURI + "4326", from: toDegrees, northFirst: true, degrees: true},
		{URI: epsgURI + "4490", from: toDegrees, northFirst: true, degrees: true},
		{URI: epsgURI + "3857", from: func(x, y float64) (float64, float64, bool) {
			lon, lat, ok := place(x, y)
			const r = 6378137.0
			mx, my := lon*math.Pi/180*r, math.Asinh(math.Tan(lat*math.Pi/180))*r
			return math.Round(mx*1e4) / 1e4, math.Round(my*1e4) / 1e4, ok && math.Abs(lat) < 90
		}},
	}
	if code == 0 {
		return systems, ""
	}
	own = epsgURI + strconv.Itoa(code)
	asStored := func(x, y float64) (float64, float64, bool) { return x, y, true }
	for i := range systems {
		if systems[i].URI == own {
			systems[i].from = asStored
			return systems, own
		}
	}
	return append(systems, System{URI: own, from: asStored, northFirst: geodesy.NorthFirst(code)}), own
}

// Find is the system called uri.
func Find(systems []System, uri string) (System, bool) {
	for _, s := range systems {
		if s.URI == uri {
			return s, true
		}
	}
	return System{}, false
}

// Shape is a geometry of the layer in the system, east first.
func (s System) Shape(g Shape) (Shape, bool) { return g.Moved(s.from) }

// Ordered is one of the system's shapes as it is written out: with the axes
// in the system's order.
func (s System) Ordered(g Shape) Shape {
	if s.URI == CRS84 {
		return g.RightHanded()
	}
	if s.northFirst {
		g, _ = g.Moved(func(x, y float64) (float64, float64, bool) { return y, x, true })
	}
	return g
}

// Boxes are the areas a bbox of four numbers in the system's order means:
// two where it crosses the 180th meridian. False when it is no box.
func (s System) Boxes(n [4]float64) ([]Box, bool) {
	b := Box{n[0], n[1], n[2], n[3]}
	if s.northFirst {
		b = Box{n[1], n[0], n[3], n[2]}
	}
	if b.MinY > b.MaxY {
		return nil, false
	}
	if b.MinX <= b.MaxX {
		return []Box{b}, true
	}
	if !s.degrees {
		return nil, false
	}
	return []Box{{b.MinX, b.MinY, 180, b.MaxY}, {-180, b.MinY, b.MaxX, b.MaxY}}, true
}
