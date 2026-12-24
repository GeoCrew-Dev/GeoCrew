package geodesy

import (
	"math"
	"regexp"
	"strconv"
	"strings"
)

// Place turns a position of a layer into degrees of longitude and latitude,
// on the system's own ellipsoid: between the Chinese systems and WGS 84 that
// is a hundred metres off for the old ones, and nothing to speak of for
// CGCS2000. False when it is not on the earth.
type Place func(x, y float64) (lon, lat float64, ok bool)

type ellipsoid struct{ a, f float64 }

var (
	grs80 = ellipsoid{6378137, 1 / 298.257222101}
	wgs84 = ellipsoid{a, f}
	iag75 = ellipsoid{6378140, 1 / 298.257} // Xian 1980
	kras  = ellipsoid{6378245, 1 / 298.3}   // Beijing 1954 and its new version
)

// zones are the runs of codes as in gauss: the ellipsoid, how wide a zone is,
// and the first meridian of a run without zones in front.
var zones = map[int]struct {
	e     ellipsoid
	width float64
	first float64
}{
	4491: {grs80, 6, 0}, 4502: {grs80, 6, 75}, 4513: {grs80, 3, 0}, 4534: {grs80, 3, 75},
	2327: {iag75, 6, 0}, 2338: {iag75, 6, 75}, 2349: {iag75, 3, 0}, 2370: {iag75, 3, 75},
	21413: {kras, 6, 0}, 21453: {kras, 6, 75}, 2401: {kras, 3, 0}, 2422: {kras, 3, 75},
	4568: {kras, 6, 0}, 4579: {kras, 6, 75}, 4652: {kras, 3, 0}, 4766: {kras, 3, 0}, 4782: {kras, 3, 75}, 4812: {kras, 3, 132}, 4822: {kras, 3, 135},
}

// Places is how to read positions in crs ("EPSG:4547" or WKT); nil for a
// system not known here.
func Places(crs string) Place {
	crs = strings.TrimSpace(crs)
	if strings.EqualFold(crs, "OGC:CRS84") {
		return asDegrees
	}
	if m := epsg.FindStringSubmatch(crs); m != nil {
		code, err := strconv.Atoi(m[1])
		if err != nil {
			return nil
		}
		switch code {
		case 4326, 4490, 4610, 4214, 4555, 4269, 4258, 3824, 4611:
			return asDegrees
		case 3857:
			return func(x, y float64) (float64, float64, bool) {
				return checked(x/a*180/math.Pi, math.Atan(math.Sinh(y/a))*180/math.Pi)
			}
		}
		if n := code - 32600; n > 0 && n <= 60 {
			return mercator(wgs84, float64(n)*6-183, 500000, 0, 0.9996)
		}
		if n := code - 32700; n > 0 && n <= 60 {
			return mercator(wgs84, float64(n)*6-183, 500000, 1e7, 0.9996)
		}
		for _, r := range gauss {
			n := code - r.first
			if n < 0 || n >= r.count {
				continue
			}
			z, ok := zones[r.first]
			if !ok {
				return nil
			}
			if r.zone == 0 {
				return mercator(z.e, z.first+z.width*float64(n), 500000, 0, 1)
			}
			zone := float64(r.zone + n)
			middle := zone * z.width
			if z.width == 6 {
				middle -= 3
			}
			return mercator(z.e, middle, 500000+zone*1e6, 0, 1)
		}
		return nil
	}
	return placesOfWKT(crs)
}

var (
	wktMeridian  = regexp.MustCompile(`(?i)\bPARAMETER\s*[\[(]\s*"(?:central_meridian|Longitude of natural origin)"\s*,\s*([0-9.eE+-]+)`)
	wktOrigin    = regexp.MustCompile(`(?i)\bPARAMETER\s*[\[(]\s*"(?:latitude_of_origin|Latitude of natural origin)"\s*,\s*([0-9.eE+-]+)`)
	wktNorthing  = regexp.MustCompile(`(?i)\bPARAMETER\s*[\[(]\s*"(?:False[ _]northing)"\s*,\s*([0-9.eE+-]+)`)
	wktEllipsoid = regexp.MustCompile(`(?i)\b(?:ELLIPSOID|SPHEROID)\s*[\[(]\s*"[^"]*"\s*,\s*([0-9.eE+-]+)\s*,\s*([0-9.eE+-]+)`)
)

func placesOfWKT(wkt string) Place {
	if Lines(wkt) == nil {
		return nil
	}
	if i := strings.Index(strings.ToUpper(wkt), "TARGETCRS"); i > 0 {
		wkt = wkt[:i]
	}
	if !wktGrid.MatchString(wkt) {
		return asDegrees
	}
	lon, east, scale := number(wktMeridian, wkt), number(wktEasting, wkt), number(wktScale, wkt)
	north, lat := number(wktNorthing, wkt), number(wktOrigin, wkt)
	m := wktEllipsoid.FindStringSubmatch(wkt)
	// In metres, a transverse Mercator from the equator: any other is not known here.
	if !wktTM.MatchString(wkt) || m == nil || math.IsNaN(lon) || math.IsNaN(east) || !(scale > 0) || lat != 0 || !inMetres(wkt) {
		return nil
	}
	if math.IsNaN(north) {
		north = 0
	}
	axis, err1 := strconv.ParseFloat(m[1], 64)
	flat, err2 := strconv.ParseFloat(m[2], 64)
	if err1 != nil || err2 != nil || flat < 100 || axis < 6e6 || axis > 7e6 {
		return nil
	}
	return mercator(ellipsoid{axis, 1 / flat}, lon, east, north, scale)
}

func inMetres(wkt string) bool {
	last := 0.0
	for _, m := range wktUnit.FindAllStringSubmatch(wkt, -1) {
		if n := strings.ToLower(m[1]); !strings.HasPrefix(n, "degree") && !strings.HasPrefix(n, "unity") {
			last, _ = strconv.ParseFloat(m[2], 64)
		}
	}
	return last == 1
}

func asDegrees(x, y float64) (float64, float64, bool) { return checked(x, y) }

func checked(lon, lat float64) (float64, float64, bool) {
	return lon, lat, math.Abs(lon) <= 360 && math.Abs(lat) <= 90
}

// mercator reads a transverse Mercator grid: Krüger's series in the third
// flattening, to its fourth power, good to a millimetre in a zone.
func mercator(e ellipsoid, lon0, east, north, scale float64) Place {
	n := e.f / (2 - e.f)
	n2, n3, n4 := n*n, n*n*n, n*n*n*n
	ra := e.a / (1 + n) * (1 + n2/4 + n4/64) * scale
	beta := [4]float64{n/2 - 2*n2/3 + 37*n3/96 - n4/360, n2/48 + n3/15 - 437*n4/1440, 17*n3/480 - 37*n4/840, 4397 * n4 / 161280}
	ecc := math.Sqrt(e.f * (2 - e.f))
	return func(x, y float64) (float64, float64, bool) {
		xi, eta := (y-north)/ra, (x-east)/ra
		if math.IsNaN(xi) || math.IsNaN(eta) || math.Abs(eta) > 1 || math.Abs(xi) > 2 {
			return 0, 0, false
		}
		p, q := xi, eta
		for j, c := range beta {
			k := 2 * float64(j+1)
			p -= c * math.Sin(k*xi) * math.Cosh(k*eta)
			q -= c * math.Cos(k*xi) * math.Sinh(k*eta)
		}
		// The latitude on the ellipsoid from the conformal one, by Newton's steps.
		t := math.Sin(p) / math.Hypot(math.Sinh(q), math.Cos(p))
		tau := t
		for range 6 {
			s := math.Sinh(ecc * math.Atanh(ecc*tau/math.Hypot(1, tau)))
			at := tau*math.Hypot(1, s) - s*math.Hypot(1, tau)
			step := (t - at) / math.Hypot(1, at) * (1 + (1-ecc*ecc)*tau*tau) / ((1 - ecc*ecc) * math.Hypot(1, tau))
			tau += step
			if math.Abs(step) < 1e-14 {
				break
			}
		}
		lon := lon0 + math.Atan2(math.Sinh(q), math.Cos(p))*180/math.Pi
		if lon > 180 {
			lon -= 360
		}
		return checked(lon, math.Atan(tau)*180/math.Pi)
	}
}
