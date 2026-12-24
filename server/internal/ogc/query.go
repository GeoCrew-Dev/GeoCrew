package ogc

import (
	"encoding/json"
	"errors"
	"fmt"
	"math"
	"net/url"
	"strconv"
	"strings"
	"time"
)

const (
	DefaultLimit = 1000
	MaxLimit     = 10000
)

// Property is something features can be asked for by: a field of the layer
// or what comes with every row. Name is what it is called, Type as protocol
// v1 7.2.
type Property struct{ Name, Type string }

// Taken are the parameters a request for features has of its own: a field
// called like one of them cannot be asked for.
var Taken = map[string]bool{"limit": true, "bbox": true, "bbox-crs": true, "datetime": true, "crs": true, "cursor": true, "f": true}

// Asked is what a request for features asks for.
type Asked struct {
	Limit    int
	Cursor   string
	In       System // the system to answer in
	boxes    []Box
	boxIn    System
	from, to time.Time // zero for no end
	timed    bool
	equal    map[string]string // by the property's name
	types    map[string]string
}

// Bad is a request that cannot be answered, and why.
type Bad struct{ error }

func bad(format string, a ...any) error { return Bad{fmt.Errorf(format, a...)} }

// CheckFormat takes the one format there is, and none.
func CheckFormat(q url.Values) error {
	if f := q.Get("f"); f != "" && f != "json" {
		return bad("f is json")
	}
	return nil
}

// Only refuses parameters besides those named.
func Only(q url.Values, names ...string) error {
	for k := range q {
		known := false
		for _, n := range names {
			known = known || n == k
		}
		if !known {
			return bad("there is no parameter %q", k)
		}
	}
	return CheckFormat(q)
}

// SystemOf reads crs or bbox-crs; CRS84 when it is not there.
func SystemOf(q url.Values, name string, systems []System) (System, error) {
	uri := q.Get(name)
	if uri == "" {
		uri = CRS84
	}
	s, ok := Find(systems, uri)
	if !ok {
		return System{}, bad("%s is one of the collection's crs", name)
	}
	return s, nil
}

// Parse reads the parameters of a request for features that can be asked for
// by [properties] and be had in [systems].
func Parse(q url.Values, properties []Property, systems []System) (Asked, error) {
	a := Asked{Limit: DefaultLimit, Cursor: q.Get("cursor"), equal: map[string]string{}, types: map[string]string{}}
	if err := CheckFormat(q); err != nil {
		return a, err
	}
	for _, p := range properties {
		a.types[p.Name] = p.Type
	}
	for k, values := range q {
		if len(values) > 1 {
			return a, bad("%s is there twice", k)
		}
		if Taken[k] {
			continue
		}
		typ, ok := a.types[k]
		if !ok || typ == "json" {
			return a, bad("there is no parameter %q", k)
		}
		if err := fits(typ, values[0]); err != nil {
			return a, bad("%s: %v", k, err)
		}
		a.equal[k] = values[0]
	}
	if l := q.Get("limit"); l != "" {
		n, err := strconv.Atoi(l)
		if err != nil || n < 1 {
			return a, bad("limit is 1 to %d", MaxLimit)
		}
		a.Limit = min(n, MaxLimit)
	}
	var err error
	if a.In, err = SystemOf(q, "crs", systems); err != nil {
		return a, err
	}
	if a.boxIn, err = SystemOf(q, "bbox-crs", systems); err != nil {
		return a, err
	}
	if q.Has("bbox") {
		parts := strings.Split(q.Get("bbox"), ",")
		if len(parts) != 4 && len(parts) != 6 {
			return a, bad("bbox is four numbers or, with heights, six")
		}
		n := make([]float64, len(parts))
		for i, p := range parts {
			if n[i], err = strconv.ParseFloat(strings.TrimSpace(p), 64); err != nil || math.IsNaN(n[i]) || math.IsInf(n[i], 0) {
				return a, bad("bbox is four numbers or, with heights, six")
			}
		}
		half := len(n) / 2
		var ok bool
		if a.boxes, ok = a.boxIn.Boxes([4]float64{n[0], n[1], n[half], n[half+1]}); !ok {
			return a, bad("bbox has its lower corner first")
		}
	}
	if d := q.Get("datetime"); d != "" {
		a.timed = true
		start, end, span := strings.Cut(d, "/")
		if a.from, err = instant(start, span); err == nil {
			if a.to = a.from; span {
				a.to, err = instant(end, true)
			}
		}
		if err != nil || !a.from.IsZero() && !a.to.IsZero() && a.to.Before(a.from) || a.from.IsZero() && a.to.IsZero() && !span {
			return a, bad("datetime is a time such as 2026-12-24T08:00:00Z, or two with / between them and .. for no end")
		}
	} else if q.Has("datetime") {
		return a, bad("datetime is empty")
	}
	return a, nil
}

func instant(s string, open bool) (time.Time, error) {
	if open && (s == ".." || s == "") {
		return time.Time{}, nil
	}
	return time.Parse(time.RFC3339, strings.ToUpper(s))
}

func fits(typ, value string) error {
	switch typ {
	case "integer", "real":
		if n, err := strconv.ParseFloat(value, 64); err != nil || math.IsNaN(n) {
			return errors.New("not a number")
		}
	case "boolean":
		if value != "true" && value != "false" {
			return errors.New("true or false")
		}
	}
	return nil
}

// Everything is true when nothing is left out but by the limit and the cursor.
func (a Asked) Everything() bool { return a.boxes == nil && !a.timed && len(a.equal) == 0 }

// Wants reports whether a row is asked for: its geometry in the layer's own
// coordinates (there false when it has none), when it was made, and its
// values by the properties' names.
func (a Asked) Wants(g Shape, there bool, made time.Time, value func(name string) json.RawMessage) bool {
	if a.timed && (made.IsZero() || !a.from.IsZero() && made.Before(a.from) || !a.to.IsZero() && made.After(a.to)) {
		return false
	}
	for name, want := range a.equal {
		if !same(a.types[name], value(name), want) {
			return false
		}
	}
	if a.boxes == nil {
		return true
	}
	if !there {
		return false
	}
	at, ok := a.boxIn.Shape(g)
	if !ok {
		return false
	}
	for _, b := range a.boxes {
		if at.Touches(b) {
			return true
		}
	}
	return false
}

func same(typ string, raw json.RawMessage, want string) bool {
	switch typ {
	case "integer", "real":
		var n *float64
		if json.Unmarshal(raw, &n) != nil || n == nil {
			return false
		}
		w, _ := strconv.ParseFloat(want, 64)
		return *n == w
	case "boolean":
		return string(raw) == want
	}
	var s *string
	if json.Unmarshal(raw, &s) != nil || s == nil {
		return false
	}
	if *s == want {
		return true
	}
	if typ == "datetime" {
		a, err1 := time.Parse(time.RFC3339, *s)
		b, err2 := time.Parse(time.RFC3339, want)
		return err1 == nil && err2 == nil && a.Equal(b)
	}
	return false
}
