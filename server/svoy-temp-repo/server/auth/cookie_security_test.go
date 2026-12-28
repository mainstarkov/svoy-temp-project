package main

import (
	"net/http/httptest"
	"path/filepath"
	"testing"
)

func TestProductionCookiesRemainSecureBehindProxy(t *testing.T) {
	for _, tc := range []struct {
		name, environment, appURL string
		secure                    bool
	}{
		{"proxy with local upstream", "production", "http://127.0.0.1:3000", true},
		{"proxy without configured URL", "production", "", true},
		{"HTTPS development", "development", "https://example.test", true},
		{"local HTTP development", "development", "http://127.0.0.1:3000", false},
	} {
		t.Run(tc.name, func(t *testing.T) {
			t.Setenv("NODE_ENV", tc.environment)
			t.Setenv("APP_URL", tc.appURL)
			s, err := newService(filepath.Join(t.TempDir(), "accounts.json"))
			if err != nil {
				t.Fatal(err)
			}
			w := httptest.NewRecorder()
			s.putCookie(w, "line_session", "test", 60)
			cookies := w.Result().Cookies()
			if len(cookies) != 1 || cookies[0].Secure != tc.secure || !cookies[0].HttpOnly {
				t.Fatalf("unexpected cookie security flags: %#v", cookies)
			}
		})
	}
}
