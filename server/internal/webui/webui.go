// Package webui serves the web console built into the server (ADR 0020,
// 0023): the page at / and its files under /assets/. It is built from
// server/web into dist, with the notices of what it ships at /licenses.txt;
// a server built without it says so at /.
package webui

import (
	"embed"
	"io/fs"
	"net/http"
	"strings"
)

//go:embed all:dist
var dist embed.FS

// Handler serves the console. The page itself is never cached; its files
// carry a hash in their names and hold no workspace data, so they are.
func Handler() http.Handler {
	files, _ := fs.Sub(dist, "dist")
	page, err := fs.ReadFile(files, "index.html")
	static := http.FileServerFS(files)
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("X-Content-Type-Options", "nosniff")
		// The notices of what the page ships (ADR 0023).
		if r.URL.Path == "/licenses.txt" {
			w.Header().Set("Cache-Control", "no-cache")
			static.ServeHTTP(w, r)
			return
		}
		if strings.HasPrefix(r.URL.Path, "/assets/") {
			w.Header().Set("Cache-Control", "public, max-age=31536000, immutable")
			static.ServeHTTP(w, r)
			return
		}
		w.Header().Set("Cache-Control", "no-store")
		w.Header().Set("X-Frame-Options", "DENY")
		w.Header().Set("Referrer-Policy", "no-referrer")
		if err != nil {
			w.Header().Set("Content-Type", "text/plain; charset=utf-8")
			w.WriteHeader(http.StatusNotFound)
			w.Write([]byte("这个服务端没有带网页端。This server was built without the web console.\n"))
			return
		}
		w.Header().Set("Content-Type", "text/html; charset=utf-8")
		w.Write(page)
	})
}

// Built reports whether the console is in this server.
func Built() bool {
	_, err := fs.Stat(dist, "dist/index.html")
	return err == nil
}
