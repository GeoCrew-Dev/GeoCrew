package geodesy

import (
	"encoding/json"
	"math"
	"os"
	"strings"
	"testing"
)

// The places are PROJ 9's (pyproj): each system to its own longitude and
// latitude; the two of Hong Kong with the seven parameters to WGS 84. Which
// of the two comes first is EPSG's order of axes, from pyproj too.
func TestDegrees(t *testing.T) {
	for _, c := range []struct {
		crs            string
		x, y, lon, lat float64
		northFirst     bool
	}{
		{"EPSG:4547", 547950.585, 3386734.415, 114.5000000051, 30.6000000044, true},
		{"EPSG:4547", 827167.158, 4570124.909, 117.8999999992, 41.2000000031, true},
		{"EPSG:4508", 1035336.690, 4604812.964, 117.4000000022, 41.3999999987, true},
		{"EPSG:4497", 19293062.441, 3767033.963, 108.7599999956, 34.0100000033, true},
		{"EPSG:4528", 40585332.295, 4435559.971, 120.9999999945, 40.0499999963, true},
		{"EPSG:4513", 25526278.044, 4229740.237, 75.2999999960, 38.1999999986, true},
		{"EPSG:4554", 514896.201, 5329566.076, 135.1999999987, 48.0999999991, true},
		{"EPSG:4491", 13491386.345, 4362916.476, 74.9000000026, 39.3999999966, true},
		{"EPSG:2382", 1183536.315, 4460314.362, 119.0000000042, 39.9999999968, true},
		{"EPSG:2349", 25508662.645, 4318510.756, 75.0999999954, 38.9999999978, true},
		{"EPSG:2334", 20586926.436, 3309370.124, 117.9000000014, 29.8999999969, true},
		{"EPSG:21420", 20518627.461, 3686103.444, 117.2000000021, 33.2999999996, true},
		{"EPSG:21463", 575344.495, 5263412.331, 135.9999999974, 47.5000000005, true},
		{"EPSG:2433", 564519.074, 3786134.973, 108.7000000008, 34.1999999982, true},
		{"EPSG:4579", 500000.000, 4429607.368, 75.0000000000, 40.0000000018, true},
		{"EPSG:4656", 29548285.922, 4851860.926, 87.6000000055, 43.8000000010, true},
		{"EPSG:4766", 30538595.319, 3320239.769, 90.4000000007, 30.0000000004, true},
		{"EPSG:4782", 576968.320, 4418891.587, 75.9000000016, 39.8999999976, true},
		{"EPSG:4812", 460575.924, 4985153.929, 131.5000000058, 45.0000000043, true},
		{"EPSG:4822", 477742.139, 5351923.273, 134.6999999992, 48.2999999993, true},
		{"EPSG:32650", 533436.449, 4583239.589, 117.4000000049, 41.3999999995, false},
		{"EPSG:32756", 416114.555, 6326179.909, 152.0999999962, -33.2000000023, false},
		{"EPSG:3857", 12712685.849, 4579425.813, 114.2000000037, 38.0000000009, false},
		{"EPSG:3825", 179001.569, 2699502.314, 118.2999999952, 24.4000000030, false},
		{"EPSG:3826", 300470.412, 2765870.634, 121.4999999969, 25.0000000029, false},
		{"EPSG:2326", 835000, 820000, 114.1645672265, 22.3190022875, true},
		{"EPSG:4611", 114.2, 22.4, 114.2024570305, 22.3984700010, true},
	} {
		p := Degrees(c.crs)
		if p == nil {
			t.Errorf("%s is not known", c.crs)
			continue
		}
		// A tenth of a millimetre on the ground.
		if lon, lat, ok := p(c.x, c.y); !ok || math.Abs(lon-c.lon) > 1e-9 || math.Abs(lat-c.lat) > 1e-9 {
			t.Errorf("%s: %.10f %.10f %v, want %.10f %.10f", c.crs, lon, lat, ok, c.lon, c.lat)
		}
		if got := NorthFirst(Code(c.crs)); got != c.northFirst {
			t.Errorf("%s: north first %v", c.crs, got)
		}
	}
	for _, crs := range []string{"EPSG:4490", "epsg:4326", "OGC:CRS84", "EPSG:4214"} {
		if lon, lat, ok := Degrees(crs)(108.76, 34.01); !ok || lon != 108.76 || lat != 34.01 {
			t.Errorf("%s: %v %v %v", crs, lon, lat, ok)
		}
	}
}

func TestDegreesOfWKT(t *testing.T) {
	const esri = `PROJCS["x",GEOGCS["GCS_x",DATUM["D_China_2000",SPHEROID["GRS_1980",6378137.0,298.257222101]],PRIMEM["Greenwich",0.0],UNIT["Degree",0.0174532925199433]],PROJECTION["Transverse_Mercator"],PARAMETER["False_Easting",500000.0],PARAMETER["False_Northing",0.0],PARAMETER["Central_Meridian",111.0],PARAMETER["Scale_Factor",1.0],PARAMETER["Latitude_Of_Origin",0.0],UNIT["Meter",1.0]]`
	const wkt2 = `PROJCRS["工地",BASEGEOGCRS["x",DATUM["China 2000",ELLIPSOID["GRS 1980",6378137,298.257222101,LENGTHUNIT["metre",1]]],PRIMEM["Greenwich",0,ANGLEUNIT["degree",0.0174532925199433]]],CONVERSION["x",METHOD["Transverse Mercator",ID["EPSG",9807]],PARAMETER["Latitude of natural origin",0,ANGLEUNIT["degree",0.0174532925199433]],PARAMETER["Longitude of natural origin",111,ANGLEUNIT["degree",0.0174532925199433]],PARAMETER["Scale factor at natural origin",1,SCALEUNIT["unity",1]],PARAMETER["False easting",500000,LENGTHUNIT["metre",1]],PARAMETER["False northing",0,LENGTHUNIT["metre",1]]],CS[Cartesian,2],AXIS["(E)",east,ORDER[1],LENGTHUNIT["metre",1]],AXIS["(N)",north,ORDER[2],LENGTHUNIT["metre",1]]]`
	for name, x := range map[string]struct {
		crs  string
		x, y float64
	}{
		"WKT1": {esri, 1035336.690, 4604812.964}, "WKT2": {wkt2, 1035336.690, 4604812.964},
		"in kilometres": {strings.Replace(esri, `UNIT["Meter",1.0]`, `UNIT["Kilometer",1000.0]`, 1), 500 + 535.336690, 4604.812964},
	} {
		if name == "in kilometres" {
			// The false easting is in the grid's unit too.
			x.crs = strings.Replace(x.crs, `"False_Easting",500000.0`, `"False_Easting",500.0`, 1)
		}
		p := Degrees(x.crs)
		if p == nil {
			t.Errorf("%s is not known", name)
			continue
		}
		if lon, lat, ok := p(x.x, x.y); !ok || math.Abs(lon-117.4000000022) > 1e-9 || math.Abs(lat-41.3999999987) > 1e-9 {
			t.Errorf("%s: %.10f %.10f %v", name, lon, lat, ok)
		}
	}
	const degrees = `GEOGCRS["CGCS2000",DATUM["China 2000",ELLIPSOID["CGCS2000",6378137,298.257222101]],CS[ellipsoidal,2],AXIS["lat",north,ANGLEUNIT["degree",0.0174532925199433]]]`
	if p := Degrees(degrees); p == nil {
		t.Error("degrees in WKT are not known")
	}
	for name, crs := range map[string]string{
		"another datum":           strings.Replace(esri, "D_China_2000", "D_Tokyo", 1),
		"a shift":                 strings.Replace(esri, `298.257222101]`, `298.257222101],TOWGS84[1,2,3]`, 1),
		"another meridian":        strings.Replace(esri, `"Greenwich",0.0`, `"Paris",2.33`, 1),
		"another projection":      strings.Replace(esri, "Transverse_Mercator", "Lambert_Conformal_Conic_2SP", 1),
		"no meridian":             strings.Replace(esri, "Central_Meridian", "Somewhere", 1),
		"nothing":                 "",
		"another code":            "EPSG:27700",
		"a site without a datum":  `ENGCRS["site",EDATUM["x"],CS[Cartesian,2],LENGTHUNIT["metre",1]]`,
		"code past any that fits": "EPSG:99999999999",
	} {
		if Degrees(crs) != nil {
			t.Errorf("%s: taken for a system it is not", name)
		}
	}
}

func TestDegreesOffTheEarth(t *testing.T) {
	for crs, at := range map[string][2]float64{
		"EPSG:4490": {4e7, 3e6}, "EPSG:4547": {36500000, 3765000}, "EPSG:4326": {math.NaN(), 40}, "EPSG:32650": {500000, 1.2e7}, "EPSG:2326": {1e8, 1e8},
	} {
		if lon, lat, ok := Degrees(crs)(at[0], at[1]); ok {
			t.Errorf("%s %v: %v %v", crs, at, lon, lat)
		}
	}
}

// testdata/places.json has positions and their degrees as PROJ 9 gives them
// (pyproj, each system on its own ellipsoid): [crs, x, y, lon, lat].
func TestDegreesAsPROJ(t *testing.T) {
	b, err := os.ReadFile("testdata/places.json")
	if err != nil {
		t.Fatal(err)
	}
	var cases [][5]any
	if err := json.Unmarshal(b, &cases); err != nil {
		t.Fatal(err)
	}
	for _, c := range cases {
		crs := c[0].(string)
		p := Degrees(crs)
		if p == nil {
			t.Errorf("%.60s is not known", crs)
			continue
		}
		lon, lat, ok := p(c[1].(float64), c[2].(float64))
		if d := Distance(lon, lat, c[3].(float64), c[4].(float64)); !ok || !(d < 0.002) {
			t.Errorf("%.60s: %v, %v is %v m off", crs, lon, lat, d)
		}
	}
}
