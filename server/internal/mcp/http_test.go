package mcp

import (
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
)

func TestServeHTTP(t *testing.T) {
	s := &Server{Name: "geocrew", Version: "test"}
	post := func(body string) *httptest.ResponseRecorder {
		w := httptest.NewRecorder()
		s.ServeHTTP(w, httptest.NewRequest(http.MethodPost, "/mcp", strings.NewReader(body)))
		return w
	}

	w := httptest.NewRecorder()
	s.ServeHTTP(w, httptest.NewRequest(http.MethodGet, "/mcp", nil))
	if w.Code != http.StatusMethodNotAllowed || w.Header().Get("Allow") != "POST" {
		t.Fatalf("GET: %d %q", w.Code, w.Header().Get("Allow"))
	}

	w = post(`{"jsonrpc":"2.0","id":1,"method":"ping"}`)
	if w.Code != http.StatusOK || w.Header().Get("Content-Type") != "application/json" {
		t.Fatalf("ping: %d %q", w.Code, w.Header().Get("Content-Type"))
	}
	var r struct {
		ID     int            `json:"id"`
		Result map[string]any `json:"result"`
	}
	if err := json.Unmarshal(w.Body.Bytes(), &r); err != nil || r.ID != 1 {
		t.Fatalf("ping body %s: %v", w.Body, err)
	}

	w = post(`{"jsonrpc":"2.0","method":"notifications/initialized"}`)
	if w.Code != http.StatusAccepted || w.Body.Len() != 0 {
		t.Fatalf("a notification gets 202 and no body: %d %q", w.Code, w.Body)
	}

	w = post(`{"jsonrpc":"2.0","id":2,"method":"ping","params":"` + strings.Repeat("x", MaxBody) + `"}`)
	var e struct {
		ID    json.RawMessage `json:"id"`
		Error rpcError        `json:"error"`
	}
	if w.Code != http.StatusRequestEntityTooLarge || json.Unmarshal(w.Body.Bytes(), &e) != nil || e.Error.Code != codeInvalidRequest || string(e.ID) != "null" {
		t.Fatalf("too large: %d %s", w.Code, w.Body)
	}
}
