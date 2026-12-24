package api

import (
	"net/http"

	"github.com/GeoCrew-Dev/GeoCrew/server/internal/ogc"
	v1 "github.com/GeoCrew-Dev/GeoCrew/server/internal/store/v1"
)

// What desktop GIS read to know a layer's fields and what it can be asked
// for (protocol v1 17.4): the JSON Schema of a collection, and the OpenAPI
// document of them all.

// ogcTypeOf is a field's type (protocol v1 7.2) in JSON Schema.
func ogcTypeOf(typ string) map[string]any {
	switch typ {
	case "integer":
		return map[string]any{"type": "integer", "format": "int64"}
	case "real":
		return map[string]any{"type": "number"}
	case "boolean":
		return map[string]any{"type": "boolean"}
	case "date":
		return map[string]any{"type": "string", "format": "date"}
	case "datetime":
		return map[string]any{"type": "string", "format": "date-time"}
	case "json":
		return map[string]any{}
	}
	return map[string]any{"type": "string"}
}

func (s *Server) ogcSchemaOf(w http.ResponseWriter, r *http.Request) {
	l, ok := s.ogcLayer(w, r)
	if !ok || !s.ogcPlain(w, r) {
		return
	}
	_, props := ogcProperties(l)
	fields := map[string]any{}
	for i, p := range props {
		f := ogcTypeOf(p.Type)
		f["title"], f["x-ogc-propertySeq"] = p.Name, i+1
		fields[p.Name] = f
	}
	if l.GeometryType != "None" {
		// Under a name no field has, as the geometry is no property.
		name := "geometry"
		for fields[name] != nil {
			name += "_"
		}
		fields[name] = map[string]any{"$ref": "https://geojson.org/schema/" + l.GeometryType + ".json", "x-ogc-role": "primary-geometry"}
	}
	ogcWrite(w, ogcSchema, map[string]any{
		"$schema": "https://json-schema.org/draft/2020-12/schema", "$id": ogcBase(r) + "/collections/" + l.ID + "/schema",
		"type": "object", "title": ogcName(l), "properties": fields,
	})
}

func (s *Server) ogcAPI(w http.ResponseWriter, r *http.Request) {
	if !s.ogcPlain(w, r) {
		return
	}
	who := ogcWho(r)
	answer := func(description, typ string) map[string]any {
		refused := map[string]any{"$ref": "#/components/responses/Error"}
		return map[string]any{"200": map[string]any{"description": description, "content": map[string]any{typ: map[string]any{"schema": map[string]any{"type": "object"}}}},
			"400": refused, "401": refused, "403": refused, "404": refused}
	}
	get := func(id, summary, typ string, params ...any) map[string]any {
		op := map[string]any{"operationId": id, "summary": summary, "responses": answer(summary, typ)}
		if len(params) > 0 {
			op["parameters"] = params
		}
		return map[string]any{"get": op}
	}
	paths := map[string]any{
		"/":            get("landing", who.ws.Name, "application/json"),
		"/api":         get("api", "This document", ogcOpenAPI),
		"/conformance": get("conformance", "Conformance classes", "application/json"),
		"/collections": get("collections", "The layers", "application/json"),
	}
	feature := map[string]any{"name": "featureId", "in": "path", "required": true, "schema": map[string]any{"type": "string"}}
	for _, l := range who.layers {
		at, name := "/collections/"+l.ID, ogcName(l)
		paths[at] = get("collection_"+l.ID, name, "application/json")
		paths[at+"/schema"] = get("schema_"+l.ID, name, ogcSchema)
		params := ogcParameters(l)
		paths[at+"/items"] = get("items_"+l.ID, name, ogcGeoJSON, params...)
		paths[at+"/items/{featureId}"] = get("item_"+l.ID, name, ogcGeoJSON, feature, params[0])
	}
	ogcWrite(w, ogcOpenAPI, map[string]any{
		"openapi":  "3.0.3",
		"info":     map[string]any{"title": who.ws.Name, "version": s.Version, "description": who.about()},
		"servers":  []any{map[string]any{"url": ogcBase(r)}},
		"security": []any{map[string]any{"basic": []any{}}, map[string]any{"bearer": []any{}}},
		"paths":    paths,
		"components": map[string]any{
			"securitySchemes": map[string]any{"basic": map[string]any{"type": "http", "scheme": "basic"}, "bearer": map[string]any{"type": "http", "scheme": "bearer"}},
			"responses": map[string]any{"Error": map[string]any{"description": "Error", "content": map[string]any{"application/json": map[string]any{"schema": map[string]any{
				"type": "object", "required": []string{"error", "message"}, "properties": map[string]any{"error": map[string]any{"type": "string"}, "message": map[string]any{"type": "string"}}}}}}},
		},
	})
}

// ogcParameters are what the features of l can be asked for by, crs first.
func ogcParameters(l v1.OGCLayer) []any {
	uris := []string{}
	for _, s := range ogcSystems(l) {
		uris = append(uris, s.URI)
	}
	param := func(name, description string, schema map[string]any) map[string]any {
		return map[string]any{"name": name, "in": "query", "required": false, "description": description, "schema": schema, "style": "form", "explode": false}
	}
	crs := map[string]any{"type": "string", "format": "uri", "default": ogc.CRS84, "enum": uris}
	out := []any{
		param("crs", "The coordinate system to answer in", crs),
		param("limit", "The most features of a page", map[string]any{"type": "integer", "minimum": 1, "maximum": ogc.MaxLimit, "default": ogc.DefaultLimit}),
		param("bbox", "Only features that touch this box", map[string]any{"type": "array", "minItems": 4, "maxItems": 6, "items": map[string]any{"type": "number"}}),
		param("bbox-crs", "The coordinate system of bbox", crs),
		param("datetime", "Only features collected at this time or between two", map[string]any{"type": "string"}),
		param("cursor", "Only as a next link has it", map[string]any{"type": "string"}),
		param("f", "The format", map[string]any{"type": "string", "enum": []string{"json"}}),
	}
	_, props := ogcProperties(l)
	for _, p := range props {
		if p.Type != "json" && !ogc.Taken[p.Name] {
			out = append(out, param(p.Name, "Only features with this value", ogcTypeOf(p.Type)))
		}
	}
	return out
}
