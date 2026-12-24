package geodesy

import (
	"encoding/json"
	"math"
	"os"
	"testing"
)

// testdata/places.json has positions and their degrees as PROJ 9 gives them
// (pyproj, each system on its own ellipsoid): [crs, x, y, lon, lat].
func TestPlaces(t *testing.T) {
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
		p := Places(crs)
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

func TestPlacesNotKnown(t *testing.T) {
	for _, crs := range []string{"", "EPSG:27700", "EPSG:2326", "EPSG:99999999999", "WGS 84", `PROJCRS["x",METHOD["Lambert Conic Conformal (2SP)"],LENGTHUNIT["metre",1]]`} {
		if Places(crs) != nil {
			t.Errorf("%q is read", crs)
		}
	}
	for _, at := range [][2]float64{{math.NaN(), 0}, {0, 91}, {1e9, 1e9}, {math.Inf(1), 0}} {
		for _, crs := range []string{"EPSG:4490", "EPSG:4547"} {
			if _, _, ok := Places(crs)(at[0], at[1]); ok && !(crs == "EPSG:4547" && at == [2]float64{0, 91}) {
				t.Errorf("%s: %v is a place", crs, at)
			}
		}
	}
}
