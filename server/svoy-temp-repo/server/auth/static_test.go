package main

import (
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"testing"
)

func TestAuthStaticServesOnlyPublicAssets(t *testing.T) {
	dir := t.TempDir()
	if err := os.Mkdir(filepath.Join(dir, "assets"), 0700); err != nil {
		t.Fatal(err)
	}
	for _, name := range []string{"index.html", "accounts.json", "assets/app.js", "assets/private.json", "assets/.hidden.js"} {
		if err := os.WriteFile(filepath.Join(dir, name), []byte("fixture"), 0600); err != nil {
			t.Fatal(err)
		}
	}
	outside := filepath.Join(t.TempDir(), "outside.js")
	if err := os.WriteFile(outside, []byte("fixture"), 0600); err != nil {
		t.Fatal(err)
	}
	if err := os.Symlink(outside, filepath.Join(dir, "assets", "outside.js")); err != nil {
		t.Fatal(err)
	}
	handler := authStatic(dir)
	for path, status := range map[string]int{
		"/": 200, "/assets/app.js": 200, "/accounts.json": 404, "/assets/": 404,
		"/assets/private.json": 404, "/assets/.hidden.js": 404, "/assets/outside.js": 404,
	} {
		w := httptest.NewRecorder()
		handler.ServeHTTP(w, httptest.NewRequest(http.MethodGet, path, nil))
		if w.Code != status {
			t.Errorf("%s returned %d, want %d", path, w.Code, status)
		}
	}
}
