package main

import (
	"crypto/sha256"
	"encoding/base64"
	"net/http"
	"net/http/httptest"
	"net/url"
	"regexp"
	"strings"
	"testing"
)

func TestAndroidGoogleHandoff(t *testing.T) {
	t.Setenv("GOOGLE_CLIENT_ID", "fixture-client")
	t.Setenv("GOOGLE_CLIENT_SECRET", "fixture-secret")
	t.Setenv("COACH_APP_URL", "https://coach.example.test")
	t.Setenv("ATHLETE_APP_URL", "https://athlete.example.test")
	s, handler := testService(t)
	s.exchange = func(_ *http.Request, _ oauthFlow, _, _, _ string) (identity, error) {
		return identity{Key: "google:fixture", Provider: "google", Email: "fixture@example.test", Verified: true, Name: "Тестовый Пользователь"}, nil
	}
	for _, tc := range []struct{ surface, app, packageName string }{
		{"coach", "", "coach"}, {"1", "", "athlete"},
		{"coach-new", "", "coach"}, {"athlete-new", "", "athlete"},
		{"coach", "unified", "app"}, {"1", "unified", "app"},
	} {
		surface := tc.surface
		t.Run(surface+"/"+tc.packageName, func(t *testing.T) {
			verifier := strings.Repeat("a", 43)
			digest := sha256.Sum256([]byte(verifier))
			challenge := base64.RawURLEncoding.EncodeToString(digest[:])
			headers := map[string]string{"X-Aspart-House": surface}
			start := perform(t, handler, "GET", "/api/auth/android/start?challenge="+challenge+"&app="+tc.app, "", headers)
			if start.Code != 303 {
				t.Fatalf("start status %d", start.Code)
			}
			destination, err := url.Parse(start.Header().Get("Location"))
			if err != nil {
				t.Fatal(err)
			}
			callback := perform(t, handler, "GET", "/api/auth/oauth/google/callback?state="+destination.Query().Get("state")+"&code=fixture-code", "", headers, start.Result().Cookies()...)
			token := regexp.MustCompile("code=([a-f0-9]{64})").FindStringSubmatch(callback.Body.String())
			if callback.Code != 200 || len(token) != 2 || !strings.Contains(callback.Body.String(), "package=ru.svoytemp."+tc.packageName+";") {
				t.Fatalf("native callback status %d", callback.Code)
			}
			redeem := func(surface, value string) *httptest.ResponseRecorder {
				r := httptest.NewRequest("POST", "/api/auth/android/complete", strings.NewReader(url.Values{"code": {token[1]}, "verifier": {value}}.Encode()))
				r.Header.Set("Content-Type", "application/x-www-form-urlencoded")
				r.Header.Set("X-Aspart-House", surface)
				w := httptest.NewRecorder()
				handler.ServeHTTP(w, r)
				return w
			}
			if redeem("wrong", verifier).Code != 403 || redeem(surface, strings.Repeat("b", 43)).Code != 403 {
				t.Fatal("unbound exchange succeeded")
			}
			result := redeem(surface, verifier)
			if expected(t, result, 200)["mfa"] != true {
				t.Fatalf("exchange status %d", result.Code)
			}
			session := expected(t, perform(t, handler, "GET", "/api/auth/session", "", headers, result.Result().Cookies()...), 200)
			if session["account"] != nil {
				t.Fatal("session before second factor")
			}
			if redeem(surface, verifier).Code != 403 {
				t.Fatal("exchange could be replayed")
			}
		})
	}
}
