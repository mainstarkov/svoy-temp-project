package main

import (
	"fmt"
	"net/http"
	"net/http/httptest"
	"net/url"
	"sync/atomic"
	"testing"
	"time"
)

func TestAccountBackedSiteSessionRevocation(t *testing.T) {
	var mode atomic.Int32
	upstream := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Path != "/api/auth/session" {
			t.Errorf("unexpected upstream path: %s", r.URL.Path)
		}
		if mode.Load() == 2 {
			http.Error(w, "unavailable", 503)
			return
		}
		cookie, _ := r.Cookie("line_session")
		if mode.Load() == 1 || cookie == nil || cookie.Value != "account-session" {
			fmt.Fprint(w, `{"account":null}`)
			return
		}
		fmt.Fprint(w, `{"account":{"id":"identity","firstName":"Анна"}}`)
	}))
	defer upstream.Close()
	endpoint, _ := url.Parse(upstream.URL)
	a := &App{db: M{"users": []M{{"id": "profile", "lineId": "identity", "role": "athlete"}}}, sessions: map[string]M{}, requireAccountBinding: true, upstream: endpoint, httpClient: upstream.Client(), admins: map[string]bool{}}
	newSession := func() string {
		req := httptest.NewRequest(http.MethodGet, "http://example.test/", nil)
		req.AddCookie(&http.Cookie{Name: "line_session", Value: "account-session"})
		w := httptest.NewRecorder()
		c := &Request{Request: req, W: w, Origin: "http://example.test"}
		a.signIn(c, M{"lineId": "identity", "userId": "profile"})
		if c.Token == "" {
			t.Fatal("site session was not created")
		}
		return c.Token
	}
	request := func(siteToken, accountToken string) int {
		r := httptest.NewRequest(http.MethodGet, "http://example.test/api/athlete/rewards", nil)
		r.AddCookie(&http.Cookie{Name: "aspart", Value: siteToken})
		if accountToken != "" {
			r.AddCookie(&http.Cookie{Name: "line_session", Value: accountToken})
		}
		w := httptest.NewRecorder()
		a.ServeHTTP(w, r)
		return w.Code
	}
	phoneProof := func(siteToken, accountToken string) string {
		r := httptest.NewRequest(http.MethodGet, "http://example.test/api/account/phone", nil)
		r.AddCookie(&http.Cookie{Name: "aspart", Value: siteToken})
		if accountToken != "" {
			r.AddCookie(&http.Cookie{Name: "line_session", Value: accountToken})
		}
		return a.approvedPhoneIdentity(&Request{Request: r, Path: r.URL.Path, Origin: "http://example.test"})
	}
	siteToken := newSession()
	a.sessions["legacy-session"] = M{"lineId": "identity", "userId": "profile", "role": "athlete", "expires": time.Now().Add(time.Hour).UnixMilli()}
	if got := request("legacy-session", "account-session"); got != 401 {
		t.Fatalf("unbound legacy session accepted: %d", got)
	}
	if got := request(siteToken, "account-session"); got != 200 {
		t.Fatalf("valid session: %d", got)
	}
	if got := phoneProof(siteToken, "account-session"); got != "identity" {
		t.Fatal("phone proof was not issued for valid account")
	}
	if got := phoneProof(siteToken, ""); got != "" {
		t.Fatal("phone proof issued without the bound account session")
	}
	if got := phoneProof(siteToken, "different-session"); got != "" {
		t.Fatal("phone proof issued with a different account session")
	}
	if got := request(siteToken, ""); got != 401 {
		t.Fatalf("missing account cookie: %d", got)
	}
	if got := request(siteToken, "different-session"); got != 401 {
		t.Fatalf("substituted account cookie: %d", got)
	}
	if got := request(siteToken, "account-session"); got != 200 {
		t.Fatalf("mismatch should not destroy legitimate session: %d", got)
	}
	mode.Store(2)
	if got := request(siteToken, "account-session"); got != 503 {
		t.Fatalf("unavailable auth must fail closed: %d", got)
	}
	mode.Store(0)
	if got := request(siteToken, "account-session"); got != 200 {
		t.Fatalf("temporary outage should not destroy session: %d", got)
	}
	mode.Store(1)
	if got := phoneProof(siteToken, "account-session"); got != "" {
		t.Fatal("phone proof issued after account session revocation")
	}
	if got := request(siteToken, "account-session"); got != 401 {
		t.Fatalf("revoked account session: %d", got)
	}
	mode.Store(0)
	if got := request(siteToken, "account-session"); got != 401 {
		t.Fatalf("revoked site session was retained: %d", got)
	}
}
