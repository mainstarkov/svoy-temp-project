package main

import (
	"io"
	"net/http"
	"net/http/httptest"
	"os"
	"strings"
	"testing"
)

type transport func(*http.Request) (*http.Response, error)

func (f transport) RoundTrip(r *http.Request) (*http.Response, error) { return f(r) }
func TestMoscow(t *testing.T) {
	file := t.TempDir() + "/key"
	key := strings.Repeat("x", 36)
	calls := 0
	code := 200
	client := &http.Client{Transport: transport(func(r *http.Request) (*http.Response, error) {
		calls++
		if r.URL.String() != endpoint+"11/1238/640.png?key="+key || r.Header.Get("Cookie") != "" {
			t.Error("wrong request")
		}
		return &http.Response{StatusCode: code, Header: http.Header{"Content-Type": {"image/png"}}, Body: io.NopCloser(strings.NewReader("\x89PNG\r\n\x1a\nabc"))}, nil
	})}
	g := &gateway{keyFile: file, client: client, slots: make(chan struct{}, 1)}
	check := func(path string, status int) {
		req := httptest.NewRequest("GET", "/map/dgis/"+path, nil)
		req.Header.Set("Cookie", "test")
		w := httptest.NewRecorder()
		g.ServeHTTP(w, req)
		if w.Code != status || strings.Contains(w.Body.String(), key) || w.Header().Get("Cache-Control") != "no-store" {
			t.Errorf("%s got %d", path, w.Code)
		}
	}
	tile := "11/1238/640.png"
	check(tile, 503)
	if err := os.WriteFile(file, []byte(key), 0600); err != nil {
		t.Fatal(err)
	}
	check("status.json", 200)
	check("11/1/1.png", 404)
	check("99/1238/640.png", 404)
	check(tile+"?key=other", 400)
	check(tile, 200)
	code = 403
	check(tile, 502)
	check(tile, 503)
	if calls != 2 {
		t.Fatal("unexpected external calls")
	}
}
