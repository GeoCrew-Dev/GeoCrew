package sqldb

import "testing"

// What a phone may send for each field type (protocol v1 7.2); anything
// else is answered with rejected / invalid_value and nothing is written.
func TestCheckValue(t *testing.T) {
	for _, c := range []struct {
		typ, raw string
		ok       bool
	}{
		{"string", `"灰岩"`, true},
		{"string", `""`, true},
		{"string", `12`, false},
		{"string", `null`, true},
		{"integer", `12`, true},
		{"integer", `-9007199254740991`, true},
		{"integer", `9007199254740992`, false},
		{"integer", `1.0`, false},
		{"integer", `1e3`, false},
		{"integer", `"12"`, false},
		{"real", `12.5`, true},
		{"real", `-1e-3`, true},
		{"real", `"12.5"`, false},
		{"integer", ` "12"`, false},
		{"boolean", `true`, true},
		{"boolean", `0`, false},
		{"boolean", `"true"`, false},
		{"date", `"2026-11-25"`, true},
		{"date", `"2026-11-25T08:00:00Z"`, false},
		{"date", `"2026-02-30"`, false},
		{"datetime", `"2026-11-25T08:00:00+08:00"`, true},
		{"datetime", `"2026-11-25T08:00:00.123Z"`, true},
		{"datetime", `"2026-11-25 08:00"`, false},
		{"json", `{"a":[1,2]}`, true},
		{"unknown", `1`, false},
		{"string", `{"a":`, false},
	} {
		msg := checkValue("Point", c.typ, "f1", []byte(c.raw))
		if (msg == "") != c.ok {
			t.Errorf("%s %s: %q", c.typ, c.raw, msg)
		}
	}
	if msg := checkValue("Point", "", "geom", []byte(`{"type":"LineString","coordinates":[[0,0],[1,1]]}`)); msg != "geom must be a Point geometry" {
		t.Errorf("geometry of another type: %q", msg)
	}
	if msg := checkValue("Point", "", "geom", []byte(`null`)); msg != "" {
		t.Errorf("a row may have no geometry: %q", msg)
	}
	if msg := checkValue("Point", "integer", "f2", []byte(`"x"`)); msg != "f2 must be integer" {
		t.Errorf("message: %q", msg)
	}
}

// A layer's order and an attachment's size are JSON numbers, not strings of
// digits (protocol v1 7.1 and 9.1).
func TestNumbersAreNotQuoted(t *testing.T) {
	for _, c := range []struct {
		msg string
		ok  bool
	}{
		{checkLayerProp("order", []byte(`2.5`)), true},
		{checkLayerProp("order", []byte(`null`)), true},
		{checkLayerProp("order", []byte(`"2"`)), false},
		{checkAttachmentField("size", []byte(`4718592`)), true},
		{checkAttachmentField("size", []byte(`"4718592"`)), false},
		{checkAttachmentField("size", []byte(`-1`)), false},
	} {
		if (c.msg == "") != c.ok {
			t.Errorf("%q", c.msg)
		}
	}
}
