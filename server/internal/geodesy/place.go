package geodesy

import (
	"math"
	"regexp"
	"strconv"
	"strings"
)

// Place takes a position from a layer's coordinates, east then north, to
// longitude and latitude in degrees; false when it is not on the earth.
type Place func(x, y float64) (lon, lat float64, ok bool)

// Degrees is how to take coordinates in crs ("EPSG:4547" or WKT) to
// longitude and latitude, as the phone and the web console do: CGCS2000 and
// what is within a metre of it as WGS 84, and the two old Chinese datums as
// they are, for which no shift holds beyond a few places. nil for a system
// not known here, rather than a place some hundred metres off.
func Degrees(crs string) Place {
	crs = strings.TrimSpace(crs)
	if code := Code(crs); code != 0 {
		return placeOf(code)
	}
	if strings.EqualFold(crs, "OGC:CRS84") {
		return asTheyAre
	}
	return placeOfWKT(crs)
}

// Code is the number of an "EPSG:…" system, 0 for one written otherwise.
func Code(crs string) int {
	if m := epsg.FindStringSubmatch(strings.TrimSpace(crs)); m != nil {
		if code, err := strconv.Atoi(m[1]); err == nil {
			return code
		}
	}
	return 0
}

// NorthFirst reports whether EPSG lists the northing or latitude of system
// [code], one that Degrees knows, before the easting or longitude.
func NorthFirst(code int) bool {
	switch code {
	case 3857, 3395, 3825, 3826:
		return false
	}
	return !(code > 32600 && code <= 32760)
}

func asTheyAre(x, y float64) (float64, float64, bool) { return onEarth(x, y) }

func onEarth(lon, lat float64) (float64, float64, bool) {
	return lon, lat, math.Abs(lat) <= 90 && math.Abs(lon) <= 360 // false for NaN too
}

type ellipsoid struct{ a, f float64 }

var (
	grs80 = ellipsoid{a, 1 / 298.257222101}
	wgs84 = ellipsoid{a, f}
	xian  = ellipsoid{6378140, 1 / 298.257}
	krass = ellipsoid{6378245, 1 / 298.3}
	intl  = ellipsoid{6378388, 1 / 297.0}
)

// The first meridian, the degrees from one to the next and the ellipsoid of
// each run in gauss, in its order.
var gaussAt = []struct {
	lon, step float64
	on        ellipsoid
}{
	{75, 6, grs80}, {75, 6, grs80}, {75, 3, grs80}, {75, 3, grs80},
	{75, 6, xian}, {75, 6, xian}, {75, 3, xian}, {75, 3, xian},
	{75, 6, krass}, {75, 6, krass}, {75, 3, krass}, {75, 3, krass},
	{75, 6, krass}, {75, 6, krass}, {75, 3, krass}, {90, 3, krass}, {75, 3, krass}, {132, 3, krass}, {135, 3, krass},
}

func placeOf(code int) Place {
	switch code {
	case 4326, 4490, 4610, 4214, 4555, 4269, 4258, 3824:
		return asTheyAre
	case 3857:
		return func(x, y float64) (float64, float64, bool) {
			return onEarth(x/a*180/math.Pi, math.Atan(math.Sinh(y/a))*180/math.Pi)
		}
	case 4611:
		return fromHongKong
	case 2326:
		grid := transverse{intl, 114.1785555555556, 22.31213333333334, 1, 836694.05, 819069.8, 1}.place()
		return func(x, y float64) (float64, float64, bool) {
			lon, lat, ok := grid(x, y)
			if !ok {
				return 0, 0, false
			}
			return fromHongKong(lon, lat)
		}
	case 3825:
		return transverse{grs80, 119, 0, 0.9999, 250000, 0, 1}.place()
	case 3826:
		return transverse{grs80, 121, 0, 0.9999, 250000, 0, 1}.place()
	}
	if code > 32600 && code <= 32660 {
		return transverse{wgs84, float64(code-32600)*6 - 183, 0, 0.9996, 500000, 0, 1}.place()
	}
	if code > 32700 && code <= 32760 {
		return transverse{wgs84, float64(code-32700)*6 - 183, 0, 0.9996, 500000, 1e7, 1}.place()
	}
	for i, r := range gauss {
		if n := code - r.first; n >= 0 && n < r.count {
			east, at := 500000.0, gaussAt[i]
			if r.zone > 0 {
				east += float64(r.zone+n) * 1e6
			}
			return transverse{at.on, at.lon + float64(n)*at.step, 0, 1, east, 0, 1}.place()
		}
	}
	return nil
}

var (
	wktMeridian = regexp.MustCompile(`(?i)\bPARAMETER\s*[\[(]\s*"(?:central_meridian|Longitude of natural origin)"\s*,\s*([0-9.eE+-]+)`)
	wktOrigin   = regexp.MustCompile(`(?i)\bPARAMETER\s*[\[(]\s*"(?:latitude_of_origin|Latitude of natural origin)"\s*,\s*([0-9.eE+-]+)`)
	wktNorthing = regexp.MustCompile(`(?i)\bPARAMETER\s*[\[(]\s*"(?:False[ _]northing)"\s*,\s*([0-9.eE+-]+)`)
	wktSpheroid = regexp.MustCompile(`(?i)\b(?:ELLIPSOID|SPHEROID)\s*[\[(]\s*"[^"]*"\s*,\s*([0-9.eE+-]+)\s*,\s*([0-9.eE+-]+)`)
	wktDatum    = regexp.MustCompile(`(?i)(?:DATUM|ENSEMBLE)\s*[\[(]\s*"([^"]*)"`)
	wktShifted  = regexp.MustCompile(`(?i)TOWGS84\s*\[|^\s*BOUNDCRS\s*\[`)
	wktSwapped  = regexp.MustCompile(`(?i)\bPRIMEM\s*[\[(]\s*"[^"]*"\s*,\s*([0-9.eE+-]+)`)
	// The datums taken as they are, as on the phone and the web console (crs.js).
	knownDatum = regexp.MustCompile(`(?i)^(D_)?(unknown|China[ _]?(Geodetic|2000)|CGCS[ _]?2000|WGS[ _]?(19)?84|World Geodetic System 1984|ITRF|Taiwan Datum 1997|TWD97|ETRS|European Terrestrial|(New )?Beijing|Xian)`)
)

func placeOfWKT(wkt string) Place {
	datum := wktDatum.FindStringSubmatch(wkt)
	if datum == nil || !knownDatum.MatchString(datum[1]) || wktShifted.MatchString(wkt) {
		return nil
	}
	if m := number(wktSwapped, wkt); m != 0 && !math.IsNaN(m) {
		return nil // counted from another meridian than Greenwich
	}
	if !wktGrid.MatchString(wkt) {
		if wktDegrees.MatchString(wkt) && wktByDegree.MatchString(wkt) {
			return asTheyAre
		}
		return nil
	}
	size := wktSpheroid.FindStringSubmatch(wkt)
	if size == nil || !wktTM.MatchString(wkt) {
		return nil
	}
	big, err1 := strconv.ParseFloat(size[1], 64)
	inverse, err2 := strconv.ParseFloat(size[2], 64)
	if err1 != nil || err2 != nil || !(big > 6e6 && big < 7e6) || !(inverse > 100) {
		return nil
	}
	t := transverse{ellipsoid{big, 1 / inverse}, number(wktMeridian, wkt), number(wktOrigin, wkt), number(wktScale, wkt), number(wktEasting, wkt), number(wktNorthing, wkt), unitOf(wkt)}
	for _, n := range []float64{t.lon, t.lat, t.scale, t.east, t.north, t.metres} {
		if math.IsNaN(n) || math.IsInf(n, 0) {
			return nil
		}
	}
	if t.scale <= 0 || t.metres <= 0 {
		return nil
	}
	return t.place()
}

// A transverse Mercator: its ellipsoid, where its meridian and origin lie,
// its scale there, the false easting and northing, and its unit in metres.
type transverse struct {
	on                         ellipsoid
	lon, lat                   float64
	scale, east, north, metres float64
}

// place undoes the projection by Krüger's series to the sixth order (Karney
// 2011, "Transverse Mercator with an accuracy of a few nanometers"), good to
// far less than a millimetre within 35° of the meridian.
func (t transverse) place() Place {
	n := t.on.f / (2 - t.on.f)
	n2, n3, n4, n5, n6 := n*n, n*n*n, n*n*n*n, n*n*n*n*n, n*n*n*n*n*n
	round := t.on.a / (1 + n) * (1 + n2/4 + n4/64 + n6/256)
	beta := [6]float64{
		n/2 - 2*n2/3 + 37*n3/96 - n4/360 - 81*n5/512 + 96199*n6/604800,
		n2/48 + n3/15 - 437*n4/1440 + 46*n5/105 - 1118711*n6/3870720,
		17*n3/480 - 37*n4/840 - 209*n5/4480 + 5569*n6/90720,
		4397*n4/161280 - 11*n5/504 - 830251*n6/7257600,
		4583*n5/161280 - 108847*n6/3991680,
		20648693 * n6 / 638668800,
	}
	alpha := [6]float64{
		n/2 - 2*n2/3 + 5*n3/16 + 41*n4/180 - 127*n5/288 + 7891*n6/37800,
		13*n2/48 - 3*n3/5 + 557*n4/1440 + 281*n5/630 - 1983433*n6/1935360,
		61*n3/240 - 103*n4/140 + 15061*n5/26880 + 167603*n6/181440,
		49561*n4/161280 - 179*n5/168 + 6601661*n6/7257600,
		34729*n5/80640 - 3418889*n6/1995840,
		212378941 * n6 / 319334400,
	}
	e := math.Sqrt(t.on.f * (2 - t.on.f))
	conformal := func(tau float64) float64 {
		s := math.Sinh(e * math.Atanh(e*tau/math.Hypot(1, tau)))
		return tau*math.Hypot(1, s) - s*math.Hypot(1, tau)
	}
	origin := math.Atan(conformal(math.Tan(t.lat * math.Pi / 180)))
	from := origin
	for j, c := range alpha {
		from += c * math.Sin(2*float64(j+1)*origin)
	}
	return func(x, y float64) (float64, float64, bool) {
		xi := from + (y-t.north)*t.metres/(t.scale*round)
		eta := (x - t.east) * t.metres / (t.scale * round)
		if !(math.Abs(xi) <= math.Pi/2+1e-9 && math.Abs(eta) <= 1) { // past the pole, or a slip some 6000 km off
			return 0, 0, false
		}
		xi1, eta1 := xi, eta
		for j, c := range beta {
			k := 2 * float64(j+1)
			xi1 -= c * math.Sin(k*xi) * math.Cosh(k*eta)
			eta1 -= c * math.Cos(k*xi) * math.Sinh(k*eta)
		}
		sh := math.Sinh(eta1)
		want := math.Sin(xi1) / math.Hypot(sh, math.Cos(xi1))
		tau := want / (1 - e*e)
		for range 8 {
			got := conformal(tau)
			step := (want - got) / math.Hypot(1, got) * (1 + (1-e*e)*tau*tau) / ((1 - e*e) * math.Hypot(1, tau))
			tau += step
			if math.Abs(step) < 1e-13*math.Max(1, math.Abs(tau)) {
				break
			}
		}
		return onEarth(math.Remainder(t.lon+math.Atan2(sh, math.Cos(xi1))*180/math.Pi, 360), math.Atan(tau)*180/math.Pi)
	}
}

// fromHongKong takes degrees on the Hong Kong 1980 datum to WGS 84 with the
// seven parameters the survey office gives.
func fromHongKong(lon, lat float64) (float64, float64, bool) {
	if _, _, ok := onEarth(lon, lat); !ok {
		return 0, 0, false
	}
	const sec = math.Pi / 180 / 3600
	const dx, dy, dz, rx, ry, rz, ds = -162.619, -276.959, -161.764, 0.067753 * sec, -2.24365 * sec, -1.15883 * sec, -1.09425e-6
	sl, cl := math.Sincos(lon * math.Pi / 180)
	sb, cb := math.Sincos(lat * math.Pi / 180)
	e2 := intl.f * (2 - intl.f)
	v := intl.a / math.Sqrt(1-e2*sb*sb)
	x, y, z := v*cb*cl, v*cb*sl, v*(1-e2)*sb
	x, y, z = dx+(1+ds)*(x-rz*y+ry*z), dy+(1+ds)*(rz*x+y-rx*z), dz+(1+ds)*(-ry*x+rx*y+z)
	e2 = wgs84.f * (2 - wgs84.f)
	flat := math.Hypot(x, y)
	b := math.Atan2(z, flat*(1-e2))
	for range 6 {
		s := math.Sin(b)
		b = math.Atan2(z+e2*wgs84.a/math.Sqrt(1-e2*s*s)*s, flat)
	}
	return onEarth(math.Atan2(y, x)*180/math.Pi, b*180/math.Pi)
}
