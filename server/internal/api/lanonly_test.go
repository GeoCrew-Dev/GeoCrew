package api

import (
	"net/http"
	"net/http/httptest"
	"testing"
)

// A leader's phone answers its own network only (ADR 0021): loopback, private and link-local addresses, not a
// carrier's shared range nor the internet.
func TestLANOnly(t *testing.T) {
	h := lanOnly(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) { w.WriteHeader(http.StatusNoContent) }))
	for addr, want := range map[string]int{
		"127.0.0.1:5000":     http.StatusNoContent,
		"[::1]:5000":         http.StatusNoContent,
		"192.168.43.17:5000": http.StatusNoContent,
		"10.0.2.2:5000":      http.StatusNoContent,
		"[fe80::1]:5000":     http.StatusNoContent,
		"[fd00::5]:5000":     http.StatusNoContent,
		"100.64.3.9:5000":    http.StatusForbidden,
		"8.8.8.8:5000":       http.StatusForbidden,
		"[2001:db8::1]:5000": http.StatusForbidden,
	} {
		r := httptest.NewRequest("GET", "/api/v1/info", nil)
		r.RemoteAddr = addr
		r.Header.Set("X-Forwarded-For", "192.168.1.2")
		w := httptest.NewRecorder()
		h.ServeHTTP(w, r)
		if w.Code != want {
			t.Errorf("%s: %d, want %d", addr, w.Code, want)
		}
	}
}
