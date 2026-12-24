package geodesy

import (
	"math"
	"testing"
)

// The lengths come from PROJ 9 and GeographicLib (pyproj): each line straight
// in its own system, cut into 2000 pieces, each taken back to longitude and
// latitude and measured on the system's ellipsoid; those in degrees and in
// web Mercator from corner to corner.
func TestLines(t *testing.T) {
	const tm = `PROJCRS["unknown",BASEGEOGCRS["unknown",DATUM["CGCS2000",ELLIPSOID["GRS 1980",6378137,298.257222101,LENGTHUNIT["metre",1]]],PRIMEM["Greenwich",0,ANGLEUNIT["degree",0.0174532925199433]]],CONVERSION["unknown",METHOD["Transverse Mercator",ID["EPSG",9807]],PARAMETER["Latitude of natural origin",0,ANGLEUNIT["degree",0.0174532925199433]],PARAMETER["Longitude of natural origin",111,ANGLEUNIT["degree",0.0174532925199433]],PARAMETER["Scale factor at natural origin",1,SCALEUNIT["unity",1]],PARAMETER["False easting",500000,LENGTHUNIT["metre",1]],PARAMETER["False northing",0,LENGTHUNIT["metre",1]]],CS[Cartesian,2],AXIS["(E)",east,ORDER[1],LENGTHUNIT["metre",1]],AXIS["(N)",north,ORDER[2],LENGTHUNIT["metre",1]]]`
	const esri = `PROJCS["x",GEOGCS["GCS_x",DATUM["D_China_2000",SPHEROID["GRS_1980",6378137.0,298.257222101]],PRIMEM["Greenwich",0.0],UNIT["Degree",0.0174532925199433]],PROJECTION["Transverse_Mercator"],PARAMETER["False_Easting",500000.0],PARAMETER["False_Northing",0.0],PARAMETER["Central_Meridian",111.0],PARAMETER["Scale_Factor",1.0],PARAMETER["Latitude_Of_Origin",0.0],UNIT["Meter",1.0]]`
	far := [][]float64{{781099.5544, 4212333.6676}, {992734.0898, 4612944.8085}, {1035336.6898, 4604812.9641}}
	for _, c := range []struct {
		crs, name string
		line      [][]float64
		want      float64
	}{
		{"EPSG:4490", "pass", [][]float64{{115.898, 40.004}, {115.902, 40.001}, {115.905, 40.003}}, 816.1271},
		{"EPSG:4326", "long", [][]float64{{114.2, 38.0}, {116.9, 41.5}, {117.4, 41.4}}, 495453.5151},
		{"EPSG:4326", "across 180°", [][]float64{{179.9, 10.0}, {-179.9, 10.1}}, 24556.5797},
		{"EPSG:4490", "with heights", [][]float64{{115.898, 40.004, 900}, {115.902, 40.001, 1200}, {115.905, 40.003, 0}}, 816.1271},
		{"EPSG:4547", "pass", [][]float64{{662073.2907, 4431699.1882}, {662421.9907, 4431373.3364}, {662673.4449, 4431600.9006}}, 816.1271},
		// Six degrees off its meridian, where the grid is a third of a percent long.
		{"EPSG:4508", "far off", far, 495453.7902},
		{"EPSG:4497", "zone in front", [][]float64{{19781099.5544, 4212333.6676}, {19992734.0898, 4612944.8085}, {20035336.6898, 4604812.9641}}, 495453.7902},
		{"EPSG:4528", "zone in front, 3 degrees", [][]float64{{40149682.4191, 4438042.0816}, {40150008.7791, 4437693.0827}, {40150275.296, 4437903.4521}}, 816.1271},
		{"epsg:2382", "Xian 1980", [][]float64{{918324.0028, 4441484.8864}, {918684.1529, 4441170.4054}, {918928.2359, 4441406.7535}}, 816.1275},
		{"EPSG:32650", "UTM", [][]float64{{254143.581, 4209515.2126}, {491653.7225, 4594269.0485}, {533436.4486, 4583239.5891}}, 495453.5440},
		{"EPSG:32756", "UTM south", [][]float64{{248024.2371, 6334383.272}, {334154.3609, 6214203.4878}}, 147835.0767},
		{"EPSG:3857", "web Mercator", [][]float64{{12712685.8486, 4579425.8129}, {13013248.4737, 5086373.6493}, {13068908.2191, 5071521.8114}}, 495453.5151},
		{tm, "WKT2", far, 495453.7902},
		{esri, "WKT1", far, 495453.7902},
		{`BOUNDCRS[SOURCECRS[` + tm + `],TARGETCRS[GEOGCRS["WGS 84",DATUM["x",ELLIPSOID["x",6378137,298.25,LENGTHUNIT["US survey foot",0.3048006]]]]]]`, "bound", far, 495453.7902},
		{`PROJCS["feet",GEOGCS["NAD83",DATUM["x",SPHEROID["GRS 1980",6378137,298.257222101]],UNIT["degree",0.0174532925199433]],PROJECTION["Lambert_Conformal_Conic_2SP"],PARAMETER["false_easting",6561666.667],UNIT["US survey foot",0.304800609601219]]`, "feet, as drawn", [][]float64{{0, 0}, {3000, 4000}}, 5000 * 0.304800609601219},
		{`GEOGCRS["China Geodetic Coordinate System 2000",DATUM["China 2000",ELLIPSOID["CGCS2000",6378137,298.257222101,LENGTHUNIT["metre",1]]],CS[ellipsoidal,2],AXIS["lat",north,ANGLEUNIT["degree",0.0174532925199433]]]`, "degrees in WKT", [][]float64{{115.898, 40.004}, {115.902, 40.001}, {115.905, 40.003}}, 816.1271},
		{"EPSG:4490", "standing still", [][]float64{{115, 40}, {115, 40}}, 0},
	} {
		m := Lines(c.crs)
		if m == nil {
			t.Errorf("%s: %.40s is not known", c.name, c.crs)
			continue
		}
		got, ok := m(c.line)
		// Half a centimetre, or three millionths of it: the scale of the far off ones is worked out on a sphere.
		if !ok || math.Abs(got-c.want) > math.Max(0.005, c.want*3e-6) {
			t.Errorf("%s (%.20s): %v %v, want %v", c.name, c.crs, got, ok, c.want)
		}
	}
}

func TestLinesNotKnown(t *testing.T) {
	for _, crs := range []string{"", "EPSG:27700", "EPSG:99999999999", "ESRI:102012", "nonsense", `ENGCRS["site",EDATUM["x"],CS[Cartesian,2],LENGTHUNIT["metre",1]]`, `GEOGCRS["x",ANGLEUNIT["grad",0.0157]]`} {
		if Lines(crs) != nil {
			t.Errorf("%q is taken for a system it is not", crs)
		}
	}
	if d, ok := Lines("EPSG:4490")([][]float64{{4e7, 3e6}, {115, 40}}); ok {
		t.Errorf("off the earth: %v", d)
	}
	if d := Distance(0, 0, 179.7, 0.3); math.Abs(d-19944127) > 60000 {
		t.Errorf("nearly antipodal: %v", d)
	}
}
