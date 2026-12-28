package main

import (
	"fmt"
	"net/http"
	"net/http/httptest"
	"net/url"
	"strings"
	"testing"
	"time"
)

func TestStateChangesRequireSameOrigin(t *testing.T) {
	t.Setenv("ATHLETE_APP_URL", "https://svtp.duckdns.org")
	for _, origin := range []string{"", "https://coach.svtp.duckdns.org"} {
		r := httptest.NewRequest(http.MethodPost, "https://svtp.duckdns.org/api/logout", strings.NewReader("{}"))
		r.Header.Set("Origin", origin)
		w := httptest.NewRecorder()
		(&App{}).ServeHTTP(w, r)
		if w.Code != http.StatusForbidden {
			t.Fatalf("status %d for origin %q", w.Code, origin)
		}
		if w.Header().Get("X-Frame-Options") != "DENY" || w.Header().Get("Strict-Transport-Security") == "" {
			t.Fatal("expected browser security headers")
		}
	}
}

func TestPublicHostSelectsRole(t *testing.T) {
	for host, coach := range map[string]bool{
		"svtp.duckdns.org": false, "athlete.svtp.duckdns.org": false, "admin.svtp.duckdns.org": false,
		"coach.svtp.duckdns.org": true, "trener.svtp.duckdns.org": true,
	} {
		r := httptest.NewRequest(http.MethodGet, "https://"+host+"/", nil)
		if !coach {
			r.Header.Set("X-Svoy-App", "coach")
		}
		if coachRequest(r) != coach {
			t.Fatalf("wrong role for %s", host)
		}
	}
}

func TestViewBudgetCapsPerNetworkAndGlobally(t *testing.T) {
	var budget viewBudget
	now := time.Unix(120, 0)
	for i := 1; i <= 30; i++ {
		if !budget.allow(fmt.Sprintf("2001:db8:20:30::%x", i), now) {
			t.Fatal("valid request was throttled prematurely")
		}
	}
	if budget.allow("2001:db8:20:30::ffff", now) {
		t.Fatal("IPv6 addresses on the same network had independent limits")
	}
	for i := 0; i < 270; i++ {
		if !budget.allow(fmt.Sprintf("192.0.%d.%d", i/256, i%256), now) {
			t.Fatal("global limit reached too soon")
		}
	}
	if budget.allow("192.0.2.1", now) || !budget.allow("192.0.2.1", now.Add(time.Minute)) {
		t.Fatal("global limit or reset did not work")
	}
}

func TestAdminSessionWorksOnlyOnAdminHost(t *testing.T) {
	t.Setenv("ADMIN_APP_URL", "")
	t.Setenv("NODE_ENV", "production")
	a := &App{
		db:     M{},
		admins: map[string]bool{"admin-identity": true},
		sessions: map[string]M{"fixture": {
			"lineId": "admin-identity", "role": "athlete", "adminEmailUntil": float64(time.Now().Add(time.Minute).UnixMilli()),
			"expires": float64(time.Now().Add(time.Minute).UnixMilli()),
		}},
	}
	for host, status := range map[string]int{
		"svtp.duckdns.org": http.StatusForbidden, "athlete.svtp.duckdns.org": http.StatusForbidden,
		"admin.svtp.duckdns.org": http.StatusOK,
	} {
		r := httptest.NewRequest(http.MethodGet, "https://"+host+"/api/moderation", nil)
		r.AddCookie(&http.Cookie{Name: "aspart", Value: "fixture"})
		w := httptest.NewRecorder()
		a.ServeHTTP(w, r)
		if w.Code != status {
			t.Fatalf("%s returned %d, want %d", host, w.Code, status)
		}
	}
}

func TestAdminLoginProxyUsesConfiguredAllowlist(t *testing.T) {
	const admin = "https://admin.example.test"
	t.Setenv("ADMIN_APP_URL", admin)
	t.Setenv("SVOY_ADMIN_ACCOUNT_IDS", "configured-admin")
	auth := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		fmt.Fprintf(w, "%s:%s", r.Header.Get("X-Svoy-Admin-Surface"), r.Header.Get("X-Svoy-Admin-IDs"))
	}))
	defer auth.Close()
	upstream, err := url.Parse(auth.URL)
	if err != nil {
		t.Fatal(err)
	}
	a := &App{upstream: upstream}
	for origin, want := range map[string]string{admin: "1:configured-admin", "https://athlete.example.test": ":"} {
		const path = "/api/auth/captcha/create"
		r := httptest.NewRequest(http.MethodPost, origin+path, nil)
		r.Header.Set("X-Svoy-Admin-Surface", "1")
		r.Header.Set("X-Svoy-Admin-IDs", "untrusted-admin")
		w := httptest.NewRecorder()
		a.proxyAccount(&Request{Request: r, W: w, Origin: origin, Path: path})
		if got := w.Body.String(); w.Code != http.StatusOK || got != want {
			t.Fatalf("origin %s: got status %d and %q, want %q", origin, w.Code, got, want)
		}
	}
}

func TestAdminEntranceAndExpiredMail(t *testing.T) {
	t.Setenv("ADMIN_APP_URL", "")
	a := &App{siteDir: "../aspart-house", db: M{}, admins: map[string]bool{"tester": true}, sessions: map[string]M{"test": {"role": "athlete", "lineId": "tester", "expires": float64(time.Now().Add(time.Hour).UnixMilli())}}}
	for _, path := range []string{"/auth/start", "/account?aspart=old"} {
		w := httptest.NewRecorder()
		a.ServeHTTP(w, httptest.NewRequest("GET", defaultAdminOrigin+path, nil))
		if w.Code != 200 || !strings.Contains(w.Body.String(), `id="admin-login"`) {
			t.Fatal(path, w.Code)
		}
	}
	r := httptest.NewRequest("GET", defaultAdminOrigin+"/api/moderation", nil)
	r.AddCookie(&http.Cookie{Name: "aspart", Value: "test"})
	w := httptest.NewRecorder()
	a.ServeHTTP(w, r)
	if w.Code != 403 {
		t.Fatalf("missing email verification: %d", w.Code)
	}
}
