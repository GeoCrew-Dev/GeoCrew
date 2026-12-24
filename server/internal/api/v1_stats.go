package api

import (
	"encoding/json"
	"net/http"
	"regexp"
	"strings"
	"time"
	_ "time/tzdata" // the zones, on computers and in containers without their own

	v1 "github.com/GeoCrew-Dev/GeoCrew/server/internal/store/v1"
)

// Statistics (protocol v1 section 15).

func (s *Server) v1StatsRoutes(mux *http.ServeMux) {
	mux.Handle("GET /api/v1/workspaces/{ws}/stats", s.v1Auth(s.v1Stats))
}

type v1StatsCellJSON struct {
	Day    string          `json:"day"`
	Member string          `json:"member"`
	Layer  string          `json:"layer"`
	Value  json.RawMessage `json:"value,omitempty"`
	Other  bool            `json:"other,omitempty"`
	Rows   int             `json:"rows"`
	Metres *float64        `json:"metres,omitempty"`
}

type v1StatsJSON struct {
	TZ         string            `json:"tz"`
	Cells      []v1StatsCellJSON `json:"cells"`
	Unmeasured int               `json:"unmeasured"`
	Values     *int              `json:"values,omitempty"`
}

func (s *Server) v1Stats(w http.ResponseWriter, r *http.Request) {
	q := r.URL.Query()
	bad := func(what string) { writeErr(w, http.StatusBadRequest, "invalid", what) }
	zone, ok := zoneOf(q.Get("tz"))
	if !ok {
		bad("tz is a time zone such as Asia/Shanghai or +08:00")
		return
	}
	for _, k := range []string{"from", "to"} {
		if d := q.Get(k); d != "" {
			if _, err := time.Parse(time.DateOnly, d); err != nil {
				bad(k + " is a day such as 2026-12-24")
				return
			}
		}
	}
	if q.Get("field") != "" && q.Get("layer") == "" {
		bad("field goes with its layer")
		return
	}
	st, err := s.V1.Stats(r.Context(), r.PathValue("ws"), v1Who(r).Member.ID, v1.StatsQuery{Zone: zone, From: q.Get("from"), To: q.Get("to"), Layer: q.Get("layer"), Field: q.Get("field")})
	if err != nil {
		s.v1Fail(w, r, err)
		return
	}
	out := v1StatsJSON{TZ: zone.String(), Cells: make([]v1StatsCellJSON, 0, len(st.Cells)), Unmeasured: st.Unmeasured}
	if q.Get("field") != "" {
		out.Values = &st.Values
	}
	for _, c := range st.Cells {
		out.Cells = append(out.Cells, v1StatsCellJSON(c))
	}
	writeJSON(w, http.StatusOK, out)
}

var offset = regexp.MustCompile(`^[+-](0\d|1[0-4]):[0-5]\d$`)

// zoneOf reads a time zone's name or a fixed offset from UTC; none is UTC.
func zoneOf(name string) (*time.Location, bool) {
	// A + that was not escaped in the address comes as a space.
	if strings.HasPrefix(name, " ") {
		name = "+" + name[1:]
	}
	if name == "" {
		name = "+00:00"
	}
	if offset.MatchString(name) {
		at, err := time.Parse("-07:00", name)
		if err != nil {
			return nil, false
		}
		_, seconds := at.Zone()
		return time.FixedZone(name, seconds), true
	}
	// Not the server's own zone, which "Local" would be.
	if name == "Local" {
		return nil, false
	}
	z, err := time.LoadLocation(name)
	return z, err == nil
}
