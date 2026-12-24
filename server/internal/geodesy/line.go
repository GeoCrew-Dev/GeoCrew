// Package geodesy measures lines on the ground, in the coordinate systems
// layers come in (protocol 7.1). Pure Go: the server has no PROJ outside its
// GDAL helper (ADR 0013), so this knows the systems teams use here and says
// when it does not know one.
package geodesy

import (
	"math"
	"regexp"
	"strconv"
	"strings"
)

const (
	a = 6378137.0
	f = 1 / 298.257223563
	b = a * (1 - f)
	// radius of the sphere that stands for the ellipsoid where only the scale
	// of a projection is worked out: the mean of its two curvatures at 35°.
	radius = 6371000.0
)

// Measure gives the length of a line of positions in metres; false when a
// position is not on the earth.
type Measure func(line [][]float64) (float64, bool)

// Lines is how to measure lines whose coordinates are in crs ("EPSG:4547" or
// WKT); nil for a system not known here.
func Lines(crs string) Measure {
	crs = strings.TrimSpace(crs)
	if m := epsg.FindStringSubmatch(crs); m != nil {
		code, err := strconv.Atoi(m[1])
		if err != nil {
			return nil
		}
		return ofCode(code)
	}
	if strings.EqualFold(crs, "OGC:CRS84") {
		return ofDegrees
	}
	return ofWKT(crs)
}

var epsg = regexp.MustCompile(`(?i)^EPSG:(\d{1,9})$`)

func ofCode(code int) Measure {
	switch code {
	case 4326, 4490, 4610, 4214, 4555, 4269, 4258, 3824, 4611:
		return ofDegrees
	case 3857:
		return ofWebMercator
	case 2326:
		return grid(836694.05, 1, 1)
	case 3825, 3826:
		return grid(250000, 0.9999, 1)
	}
	if code > 32600 && code <= 32660 || code > 32700 && code <= 32760 {
		return grid(500000, 0.9996, 1)
	}
	for _, r := range gauss {
		if n := code - r.first; n >= 0 && n < r.count {
			east := 500000.0
			if r.zone > 0 {
				east += float64(r.zone+n) * 1e6
			}
			return grid(east, 1, 1)
		}
	}
	return nil
}

// The Gauss-Krüger zones of China as runs of EPSG codes: the first code, how
// many, and the first zone where the easting has the zone in front.
var gauss = []struct{ first, count, zone int }{
	{4491, 11, 13}, {4502, 11, 0}, {4513, 21, 25}, {4534, 21, 0}, // CGCS2000
	{2327, 11, 13}, {2338, 11, 0}, {2349, 21, 25}, {2370, 21, 0}, // Xian 1980
	{21413, 11, 13}, {21453, 11, 0}, {2401, 21, 25}, {2422, 21, 0}, // Beijing 1954
	{4568, 11, 13}, {4579, 11, 0}, {4652, 5, 25}, {4766, 16, 30}, {4782, 19, 0}, {4812, 1, 0}, {4822, 1, 0}, // New Beijing
}

var (
	wktUnit     = regexp.MustCompile(`(?i)\b(?:LENGTHUNIT|UNIT)\s*[\[(]\s*"([^"]*)"\s*,\s*([0-9.eE+-]+)`)
	wktEasting  = regexp.MustCompile(`(?i)\bPARAMETER\s*[\[(]\s*"(?:False[ _]easting)"\s*,\s*([0-9.eE+-]+)`)
	wktScale    = regexp.MustCompile(`(?i)\bPARAMETER\s*[\[(]\s*"(?:scale_factor|Scale factor at natural origin)"\s*,\s*([0-9.eE+-]+)`)
	wktTM       = regexp.MustCompile(`(?i)\b(?:METHOD|PROJECTION)\s*[\[(]\s*"(?:Transverse[ _]Mercator|Gauss[ _]Kruger)`)
	wktGrid     = regexp.MustCompile(`(?i)\b(?:PROJCRS|PROJCS|PROJECTEDCRS)\s*[\[(]`)
	wktDegrees  = regexp.MustCompile(`(?i)\b(?:GEOGCRS|GEOGCS|GEODCRS|GEOGRAPHICCRS|GEODETICCRS)\s*[\[(]`)
	wktByDegree = regexp.MustCompile(`(?i)\b(?:ANGLEUNIT|UNIT)\s*[\[(]\s*"degree`)
)

func ofWKT(wkt string) Measure {
	// Bound to another system by a shift: the system itself comes first.
	if i := strings.Index(strings.ToUpper(wkt), "TARGETCRS"); i > 0 {
		wkt = wkt[:i]
	}
	if !wktGrid.MatchString(wkt) {
		if wktDegrees.MatchString(wkt) && wktByDegree.MatchString(wkt) {
			return ofDegrees
		}
		return nil
	}
	metres := unitOf(wkt)
	if !(metres > 0) || math.IsInf(metres, 0) {
		return nil
	}
	east, scale := number(wktEasting, wkt), number(wktScale, wkt)
	if wktTM.MatchString(wkt) && !math.IsNaN(east) && scale > 0 {
		return grid(east, scale, metres)
	}
	return grid(math.NaN(), 1, metres)
}

// unitOf is the unit of a grid in metres, 0 where none is said.
func unitOf(wkt string) float64 {
	// It is the last one of length: those before it are the ellipsoid's and the parameters'.
	metres := 0.0
	for _, m := range wktUnit.FindAllStringSubmatch(wkt, -1) {
		switch name := strings.ToLower(m[1]); {
		case strings.HasPrefix(name, "degree"), strings.HasPrefix(name, "radian"), strings.HasPrefix(name, "grad"), strings.HasPrefix(name, "unity"), strings.HasPrefix(name, "arc"):
		default:
			metres, _ = strconv.ParseFloat(m[2], 64)
		}
	}
	return metres
}

func number(re *regexp.Regexp, s string) float64 {
	if m := re.FindStringSubmatch(s); m != nil {
		if x, err := strconv.ParseFloat(m[1], 64); err == nil {
			return x
		}
	}
	return math.NaN()
}

func sum(line [][]float64, step func(p, q []float64) float64) (float64, bool) {
	total := 0.0
	for i := 1; i < len(line); i++ {
		if len(line[i-1]) < 2 || len(line[i]) < 2 {
			return 0, false
		}
		total += step(line[i-1], line[i])
	}
	if math.IsNaN(total) || math.IsInf(total, 0) {
		return 0, false
	}
	return total, true
}

// grid measures on a plane in units of [metres]: for a transverse Mercator
// with its false easting [east] and its scale on the meridian, by the scale
// where each piece lies; [east] NaN for another projection, as it is drawn.
func grid(east, scale, metres float64) Measure {
	return func(line [][]float64) (float64, bool) {
		return sum(line, func(p, q []float64) float64 {
			d := math.Hypot(q[0]-p[0], q[1]-p[1]) * metres
			if math.IsNaN(east) {
				return d
			}
			at := func(x float64) float64 { return 1 / (scale * math.Cosh((x-east)*metres/scale/radius)) }
			// Simpson's rule: the scale is not the same all along a long piece.
			return d * (at(p[0]) + 4*at((p[0]+q[0])/2) + at(q[0])) / 6
		})
	}
}

func ofWebMercator(line [][]float64) (float64, bool) {
	back := func(p []float64) (lon, lat float64) {
		return p[0] / a * 180 / math.Pi, math.Atan(math.Sinh(p[1]/a)) * 180 / math.Pi
	}
	return sum(line, func(p, q []float64) float64 {
		lon1, lat1 := back(p)
		lon2, lat2 := back(q)
		return Distance(lon1, lat1, lon2, lat2)
	})
}

func ofDegrees(line [][]float64) (float64, bool) {
	return sum(line, func(p, q []float64) float64 { return Distance(p[0], p[1], q[0], q[1]) })
}

// Distance is the shortest way on the WGS 84 ellipsoid between two places in
// degrees, in metres, by Vincenty's formula, as the phone measures
// (Geodesic.kt); NaN off the earth.
func Distance(lon1, lat1, lon2, lat2 float64) float64 {
	if math.Abs(lat1) > 90 || math.Abs(lat2) > 90 || math.Abs(lon1) > 360 || math.Abs(lon2) > 360 {
		return math.NaN()
	}
	rad := math.Pi / 180
	l := math.Remainder(lon2-lon1, 360) * rad
	su1, cu1 := math.Sincos(math.Atan((1 - f) * math.Tan(lat1*rad)))
	su2, cu2 := math.Sincos(math.Atan((1 - f) * math.Tan(lat2*rad)))
	lambda := l
	for range 200 {
		sl, cl := math.Sincos(lambda)
		ss := math.Hypot(cu2*sl, cu1*su2-su1*cu2*cl)
		if ss == 0 {
			return 0
		}
		cs := su1*su2 + cu1*cu2*cl
		sigma := math.Atan2(ss, cs)
		sa := cu1 * cu2 * sl / ss
		c2a := 1 - sa*sa
		cm := 0.0
		if c2a != 0 {
			cm = cs - 2*su1*su2/c2a
		}
		c := f / 16 * c2a * (4 + f*(4-3*c2a))
		before := lambda
		lambda = l + (1-c)*f*sa*(sigma+c*ss*(cm+c*cs*(-1+2*cm*cm)))
		if math.Abs(lambda-before) < 1e-12 {
			uu := c2a * (a*a - b*b) / (b * b)
			big := 1 + uu/16384*(4096+uu*(-768+uu*(320-175*uu)))
			bb := uu / 1024 * (256 + uu*(-128+uu*(74-47*uu)))
			ds := bb * ss * (cm + bb/4*(cs*(-1+2*cm*cm)-bb/6*cm*(-3+4*ss*ss)*(-3+4*cm*cm)))
			return b * big * (sigma - ds)
		}
	}
	// Nearly antipodal, where it does not settle: the great circle.
	h := math.Pow(math.Sin((lat2-lat1)*rad/2), 2) + math.Cos(lat1*rad)*math.Cos(lat2*rad)*math.Pow(math.Sin(l/2), 2)
	return 2 * 6371007.18 * math.Atan2(math.Sqrt(h), math.Sqrt(1-h))
}
