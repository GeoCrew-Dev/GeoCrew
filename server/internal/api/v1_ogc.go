package api

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"net/http"
	"net/url"
	"strconv"
	"strings"
	"sync"
	"time"

	"github.com/GeoCrew-Dev/GeoCrew/server/internal/ogc"
	"github.com/GeoCrew-Dev/GeoCrew/server/internal/perm"
	"github.com/GeoCrew-Dev/GeoCrew/server/internal/store"
	v1 "github.com/GeoCrew-Dev/GeoCrew/server/internal/store/v1"
)

// OGC API - Features (protocol v1 section 17, ADR 0020): what a member may
// take away, read by QGIS and other desktop GIS with a token of its own.

const (
	ogcPath    = "/ogc"
	ogcGeoJSON = "application/geo+json"
	ogcSchema  = "application/schema+json"
	ogcOpenAPI = "application/vnd.oai.openapi+json;version=3.0"
	// ogcBatch rows are read at a time where some are filtered out.
	ogcBatch = 2000
	// ogcPageBytes ends a page of large features before its limit.
	ogcPageBytes = 16 << 20
)

var ogcConformance = []string{
	"http://www.opengis.net/spec/ogcapi-features-1/1.0/conf/core",
	"http://www.opengis.net/spec/ogcapi-features-1/1.0/conf/oas30",
	"http://www.opengis.net/spec/ogcapi-features-1/1.0/conf/geojson",
	"http://www.opengis.net/spec/ogcapi-features-2/1.0/conf/crs",
}

func (s *Server) v1OGCRoutes(mux *http.ServeMux) {
	mux.Handle("GET "+ogcPath, s.ogcAuth(s.ogcLanding))
	mux.Handle("GET "+ogcPath+"/{$}", s.ogcAuth(s.ogcLanding))
	mux.Handle("GET "+ogcPath+"/api", s.ogcAuth(s.ogcAPI))
	mux.Handle("GET "+ogcPath+"/conformance", s.ogcAuth(s.ogcConformance))
	mux.Handle("GET "+ogcPath+"/collections", s.ogcAuth(s.ogcCollections))
	c := ogcPath + "/collections/{collection}"
	mux.Handle("GET "+c, s.ogcAuth(s.ogcCollection))
	mux.Handle("GET "+c+"/schema", s.ogcAuth(s.ogcSchemaOf))
	mux.Handle("GET "+c+"/items", s.ogcAuth(s.ogcItems))
	mux.Handle("GET "+c+"/items/{feature}", s.ogcAuth(s.ogcItem))
}

type ogcCtxKey struct{}

// ogcCaller is whom a request reads as and what they may take away. left
// are the names of layers left out because the server cannot convert them.
type ogcCaller struct {
	ws     v1.Workspace
	layers []v1.OGCLayer
	left   []string
}

func ogcWho(r *http.Request) ogcCaller {
	c, _ := r.Context().Value(ogcCtxKey{}).(ogcCaller)
	return c
}

// ogcAuth admits requests with a working token of 17.1, as a bearer token
// or as the password of basic authentication, which desktop GIS ask for.
func (s *Server) ogcAuth(next http.HandlerFunc) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		tok := ""
		if _, password, ok := r.BasicAuth(); ok {
			tok = password
		} else if h := r.Header.Get("Authorization"); len(h) > 7 && strings.EqualFold(h[:7], "Bearer ") {
			tok = h[7:]
		}
		ws, m, err := s.V1.AuthenticateOGC(r.Context(), tok)
		if err != nil {
			if errors.Is(err, store.ErrUnauthorized) {
				w.Header().Set("WWW-Authenticate", `Basic realm="GeoCrew", charset="UTF-8"`)
			}
			s.v1Fail(w, r, err)
			return
		}
		layers, err := s.V1.OGCLayers(r.Context(), ws.ID, m.ID)
		if err != nil {
			s.v1Refused(w, r, err, perm.ExportData)
			return
		}
		who := ogcCaller{ws: ws}
		for _, l := range layers {
			// One that answers with an error stops GDAL from copying all the others.
			if len(ogcSystems(l)) == 0 {
				who.left = append(who.left, ogcName(l))
				continue
			}
			who.layers = append(who.layers, l)
		}
		next(w, r.WithContext(context.WithValue(r.Context(), ogcCtxKey{}, who)))
	})
}

type ogcLink struct {
	Href  string `json:"href"`
	Rel   string `json:"rel"`
	Type  string `json:"type,omitempty"`
	Title string `json:"title,omitempty"`
}

// ogcBase is this server's address as the client reached it, up to /ogc. A
// proxy that ends TLS says so in X-Forwarded-Proto; links to http would send
// the token unencrypted.
func ogcBase(r *http.Request) string {
	scheme := "http"
	if r.TLS != nil || strings.EqualFold(r.Header.Get("X-Forwarded-Proto"), "https") {
		scheme = "https"
	}
	return scheme + "://" + r.Host + ogcPath
}

func ogcWrite(w http.ResponseWriter, typ string, v any) {
	w.Header().Set("Content-Type", typ)
	_ = json.NewEncoder(w).Encode(v)
}

// ogcFail answers a request that asks for something wrong, or a failure.
func (s *Server) ogcFail(w http.ResponseWriter, r *http.Request, err error) {
	var bad ogc.Bad
	if errors.As(err, &bad) {
		writeErr(w, http.StatusBadRequest, "invalid", bad.Error())
		return
	}
	s.v1Fail(w, r, err)
}

// ogcPlain checks that a request has no parameters but f.
func (s *Server) ogcPlain(w http.ResponseWriter, r *http.Request) bool {
	q, err := url.ParseQuery(r.URL.RawQuery)
	if err != nil {
		writeErr(w, http.StatusBadRequest, "invalid", "the query is not well formed")
		return false
	}
	if err := ogc.Only(q, "f"); err != nil {
		s.ogcFail(w, r, err)
		return false
	}
	return true
}

// about says what this is, and which layers are not in it.
func (c ogcCaller) about() string {
	if len(c.left) == 0 {
		return "同勘 GeoCrew"
	}
	return "同勘 GeoCrew。这些图层的坐标系这台服务器换算不了，没有列出 / Left out, as this server cannot convert their coordinate systems: " + strings.Join(c.left, ", ")
}

func (s *Server) ogcLanding(w http.ResponseWriter, r *http.Request) {
	if !s.ogcPlain(w, r) {
		return
	}
	base, who := ogcBase(r), ogcWho(r)
	ogcWrite(w, "application/json", map[string]any{
		"title":       who.ws.Name,
		"description": who.about(),
		"links": []ogcLink{
			{base, "self", "application/json", ""},
			{base + "/api", "service-desc", ogcOpenAPI, "OpenAPI"},
			{base + "/conformance", "conformance", "application/json", ""},
			{base + "/collections", "data", "application/json", ""},
		},
	})
}

func (s *Server) ogcConformance(w http.ResponseWriter, r *http.Request) {
	if s.ogcPlain(w, r) {
		ogcWrite(w, "application/json", map[string]any{"conformsTo": ogcConformance})
	}
}

func ogcName(l v1.OGCLayer) string {
	var name string
	_ = json.Unmarshal(l.Props["name"].Value, &name)
	return name
}

// ogcProperties are what the features of l can have: its fields by their
// ids, and who collected them and when, under names no field has.
func ogcProperties(l v1.OGCLayer) (ids []string, props []ogc.Property) {
	used := map[string]bool{}
	for _, f := range l.Fields {
		ids, props = append(ids, f.ID), append(props, ogc.Property{Name: f.Name, Type: f.Type})
		used[strings.ToLower(f.Name)] = true
	}
	for _, p := range []ogc.Property{{Name: "collected_by", Type: "string"}, {Name: "collected_at", Type: "datetime"}} {
		name := p.Name
		for i := 2; used[name]; i++ {
			name = p.Name + "_" + strconv.Itoa(i)
		}
		ids, props = append(ids, ""), append(props, ogc.Property{Name: name, Type: p.Type})
	}
	return ids, props
}

// ogcBounds is where the rows of a layer lie and when they were made, as of
// seq.
type ogcBounds struct {
	seq      int64
	box      ogc.Box
	from, to time.Time
	whole    time.Time // when every row was read
}

// ogcBoundsFor is how long the bounds only grow by the rows changed since:
// what was deleted or moved away counts until every row is read again.
const ogcBoundsFor = time.Hour

// ogcBoundsCache keeps them, brought up to date as rows of the layer change. Whose rows
// they are of is part of the key: others' places are not given away.
type ogcBoundsCache struct {
	mu   sync.Mutex
	kept map[string]ogcBounds
}

func (s *Server) ogcBounds(ctx context.Context, ws string, l v1.OGCLayer) (ogcBounds, error) {
	seq, err := s.V1.OGCSeq(ctx, ws, l)
	if err != nil {
		return ogcBounds{}, err
	}
	key := ws + "/" + l.ID + "/" + l.Owner
	c := &s.ogcCache
	c.mu.Lock()
	b, ok := c.kept[key]
	c.mu.Unlock()
	if ok && b.seq == seq {
		return b, nil
	}
	if ok && time.Since(b.whole) < ogcBoundsFor {
		l.Since, b.seq = b.seq, seq
	} else {
		b = ogcBounds{seq: seq, box: ogc.NoBox(), whole: time.Now()}
	}
	system := ogcSystems(l)[0]
	err = s.V1.OGCRows(ctx, ws, l, "", ogcBatch, func(row v1.Row) (bool, error) {
		if !row.MadeAt.IsZero() {
			at := ogcTime(row.MadeAt)
			if b.from.IsZero() || at.Before(b.from) {
				b.from = at
			}
			if at.After(b.to) {
				b.to = at
			}
		}
		if g, ok := ogc.ParseShape(row.Fields["geom"].Value); ok {
			if g, ok = system.Shape(g); ok {
				b.box.Add(g)
			}
		}
		return true, nil
	})
	if err != nil {
		return b, err
	}
	c.mu.Lock()
	defer c.mu.Unlock()
	if c.kept == nil || len(c.kept) > 5000 {
		c.kept = map[string]ogcBounds{}
	}
	c.kept[key] = b
	return b, nil
}

type ogcCollection struct {
	ID         string         `json:"id"`
	Title      string         `json:"title"`
	Links      []ogcLink      `json:"links"`
	Extent     map[string]any `json:"extent,omitempty"`
	ItemType   string         `json:"itemType"`
	CRS        []string       `json:"crs"`
	StorageCRS string         `json:"storageCrs,omitempty"`
}

func (s *Server) ogcCollectionOf(r *http.Request, l v1.OGCLayer) (ogcCollection, error) {
	href := ogcBase(r) + "/collections/" + l.ID
	c := ogcCollection{ID: l.ID, Title: ogcName(l), ItemType: "feature", CRS: []string{ogc.CRS84}, Links: []ogcLink{
		{href, "self", "application/json", ""},
		{href + "/items", "items", ogcGeoJSON, ""},
		{href + "/schema", "describedby", ogcSchema, ""},
	}}
	b, err := s.ogcBounds(r.Context(), ogcWho(r).ws.ID, l)
	if err != nil {
		return c, err
	}
	c.Extent = map[string]any{}
	if !b.from.IsZero() {
		c.Extent["temporal"] = map[string]any{"interval": [][]time.Time{{b.from, b.to}}}
	}
	if l.GeometryType == "None" {
		return c, nil
	}
	systems, own := ogc.Systems(l.CRS)
	c.CRS = nil
	for _, sys := range systems {
		c.CRS = append(c.CRS, sys.URI)
	}
	c.StorageCRS = own
	if !b.box.Empty() {
		c.Extent["spatial"] = map[string]any{"bbox": [][]float64{{b.box.MinX, b.box.MinY, b.box.MaxX, b.box.MaxY}}, "crs": ogc.CRS84}
	}
	return c, nil
}

func (s *Server) ogcCollections(w http.ResponseWriter, r *http.Request) {
	if !s.ogcPlain(w, r) {
		return
	}
	out := []ogcCollection{}
	for _, l := range ogcWho(r).layers {
		c, err := s.ogcCollectionOf(r, l)
		if err != nil {
			s.v1Fail(w, r, err)
			return
		}
		out = append(out, c)
	}
	ogcWrite(w, "application/json", map[string]any{"description": ogcWho(r).about(), "links": []ogcLink{{ogcBase(r) + "/collections", "self", "application/json", ""}}, "collections": out})
}

// ogcLayer is the layer a request names; one the caller may not take away
// is not found, as one that is not there.
func (s *Server) ogcLayer(w http.ResponseWriter, r *http.Request) (v1.OGCLayer, bool) {
	for _, l := range ogcWho(r).layers {
		if l.ID == r.PathValue("collection") {
			return l, true
		}
	}
	s.v1Fail(w, r, store.ErrNotFound)
	return v1.OGCLayer{}, false
}

func (s *Server) ogcCollection(w http.ResponseWriter, r *http.Request) {
	l, ok := s.ogcLayer(w, r)
	if !ok || !s.ogcPlain(w, r) {
		return
	}
	c, err := s.ogcCollectionOf(r, l)
	if err != nil {
		s.v1Fail(w, r, err)
		return
	}
	ogcWrite(w, "application/json", c)
}

// ogcReader turns the rows of a layer into features.
type ogcReader struct {
	layer  v1.OGCLayer
	ids    []string // of the fields, "" for what is not one
	props  []ogc.Property
	names  map[string]string // of the members
	system ogc.System
}

func (s *Server) ogcReaderOf(ctx context.Context, ws string, l v1.OGCLayer) (ogcReader, error) {
	out := ogcReader{layer: l, names: map[string]string{}}
	out.ids, out.props = ogcProperties(l)
	members, err := s.V1.Members(ctx, ws)
	for _, m := range members {
		out.names[m.ID] = m.Nickname
	}
	return out, err
}

// ogcTime is when a row was collected, to the millisecond: what is shown is
// what datetime is compared with, and more digits than that trip some GIS.
func ogcTime(at time.Time) time.Time { return at.UTC().Truncate(time.Millisecond) }

func (x ogcReader) value(row v1.Row, i int) json.RawMessage {
	if id := x.ids[i]; id != "" {
		if v := row.Fields[id].Value; len(v) > 0 {
			return v
		}
		return json.RawMessage("null")
	}
	var v any
	if x.props[i].Type == "datetime" {
		if !row.MadeAt.IsZero() {
			v = ogcTime(row.MadeAt)
		}
	} else if name, ok := x.names[row.Owner]; ok {
		v = name
	}
	b, _ := json.Marshal(v)
	return b
}

func (x ogcReader) feature(out *bytes.Buffer, row v1.Row, g ogc.Shape, there bool) error {
	out.WriteString(`{"type":"Feature","id":`)
	id, _ := json.Marshal(row.ID)
	out.Write(id)
	out.WriteString(`,"geometry":`)
	if there {
		g, there = x.system.Shape(g)
	}
	if there {
		b, err := json.Marshal(x.system.Ordered(g))
		if err != nil {
			return err
		}
		out.Write(b)
	} else {
		out.WriteString("null")
	}
	out.WriteString(`,"properties":{`)
	for i, p := range x.props {
		if i > 0 {
			out.WriteByte(',')
		}
		name, _ := json.Marshal(p.Name)
		out.Write(name)
		out.WriteByte(':')
		out.Write(x.value(row, i))
	}
	out.WriteByte('}')
	return nil
}

// ogcSystems are the coordinate systems of l; for a layer without
// geometries, those any other can be had in. None when the server cannot
// convert from it.
func ogcSystems(l v1.OGCLayer) []ogc.System {
	crs := l.CRS
	if l.GeometryType == "None" {
		crs = "OGC:CRS84"
	}
	systems, _ := ogc.Systems(crs)
	return systems
}

func (s *Server) ogcItems(w http.ResponseWriter, r *http.Request) {
	l, ok := s.ogcLayer(w, r)
	if !ok {
		return
	}
	who, systems := ogcWho(r), ogcSystems(l)
	x, err := s.ogcReaderOf(r.Context(), who.ws.ID, l)
	if err != nil {
		s.v1Fail(w, r, err)
		return
	}
	q, err := url.ParseQuery(r.URL.RawQuery)
	if err != nil {
		writeErr(w, http.StatusBadRequest, "invalid", "the query is not well formed")
		return
	}
	a, err := ogc.Parse(q, x.props, systems)
	if err != nil {
		s.ogcFail(w, r, err)
		return
	}
	x.system = a.In
	matched := -1
	if a.Everything() && a.Cursor == "" {
		if matched, err = s.V1.OGCCount(r.Context(), who.ws.ID, l); err != nil {
			s.v1Fail(w, r, err)
			return
		}
	}
	batch := ogcBatch
	if a.Everything() {
		batch = min(batch, a.Limit+1)
	}
	at := map[string]int{}
	for i, p := range x.props {
		at[p.Name] = i
	}
	var features bytes.Buffer
	n, last, more := 0, "", false
	err = s.V1.OGCRows(r.Context(), who.ws.ID, l, a.Cursor, batch, func(row v1.Row) (bool, error) {
		g, there := ogc.ParseShape(row.Fields["geom"].Value)
		if !a.Wants(g, there, ogcTime(row.MadeAt), func(name string) json.RawMessage { return x.value(row, at[name]) }) {
			return true, nil
		}
		if n == a.Limit || features.Len() > ogcPageBytes {
			more = true
			return false, nil
		}
		if n > 0 {
			features.WriteByte(',')
		}
		n, last = n+1, row.ID
		if err := x.feature(&features, row, g, there); err != nil {
			return false, err
		}
		features.WriteByte('}')
		return true, nil
	})
	if err != nil {
		s.v1Fail(w, r, err)
		return
	}
	base := ogcBase(r) + "/collections/" + l.ID
	self := base + "/items"
	if len(q) > 0 {
		self += "?" + q.Encode()
	}
	links := []ogcLink{{self, "self", ogcGeoJSON, ""}, {base, "collection", "application/json", ""}}
	if more {
		q.Set("cursor", last)
		links = append(links, ogcLink{base + "/items?" + q.Encode(), "next", ogcGeoJSON, ""})
	}
	head := map[string]any{"type": "FeatureCollection", "timeStamp": time.Now().UTC().Format(time.RFC3339), "numberReturned": n, "links": links}
	if matched >= 0 {
		head["numberMatched"] = matched
	}
	b, err := json.Marshal(head)
	if err != nil {
		s.v1Fail(w, r, err)
		return
	}
	w.Header().Set("Content-Type", ogcGeoJSON)
	w.Header().Set("Content-Crs", "<"+a.In.URI+">")
	_, _ = w.Write(b[:len(b)-1])
	_, _ = w.Write([]byte(`,"features":[`))
	_, _ = w.Write(features.Bytes())
	_, _ = w.Write([]byte("]}\n"))
}

func (s *Server) ogcItem(w http.ResponseWriter, r *http.Request) {
	l, ok := s.ogcLayer(w, r)
	if !ok {
		return
	}
	who, systems := ogcWho(r), ogcSystems(l)
	q, err := url.ParseQuery(r.URL.RawQuery)
	if err != nil {
		writeErr(w, http.StatusBadRequest, "invalid", "the query is not well formed")
		return
	}
	if err := ogc.Only(q, "f", "crs"); err != nil {
		s.ogcFail(w, r, err)
		return
	}
	system, err := ogc.SystemOf(q, "crs", systems)
	if err != nil {
		s.ogcFail(w, r, err)
		return
	}
	row, err := s.V1.OGCRow(r.Context(), who.ws.ID, l, r.PathValue("feature"))
	if err != nil {
		s.v1Fail(w, r, err)
		return
	}
	x, err := s.ogcReaderOf(r.Context(), who.ws.ID, l)
	if err != nil {
		s.v1Fail(w, r, err)
		return
	}
	x.system = system
	var out bytes.Buffer
	g, there := ogc.ParseShape(row.Fields["geom"].Value)
	if err := x.feature(&out, row, g, there); err != nil {
		s.v1Fail(w, r, err)
		return
	}
	base := ogcBase(r) + "/collections/" + l.ID
	links, _ := json.Marshal([]ogcLink{{base + "/items/" + url.PathEscape(row.ID), "self", ogcGeoJSON, ""}, {base, "collection", "application/json", ""}})
	w.Header().Set("Content-Type", ogcGeoJSON)
	w.Header().Set("Content-Crs", "<"+system.URI+">")
	_, _ = w.Write(out.Bytes())
	_, _ = w.Write([]byte(`,"links":`))
	_, _ = w.Write(links)
	_, _ = w.Write([]byte("}\n"))
}
