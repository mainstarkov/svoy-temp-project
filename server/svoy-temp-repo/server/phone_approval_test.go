package main

import (
	"net/http"
	"net/http/httptest"
	"net/url"
	"testing"
	"time"
)

func TestPhoneProxyRequiresCoachIdentity(t *testing.T) {
	upstream := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("X-Test-Approval", r.Header.Get("X-Svoy-Approved-Phone-Account"))
		w.WriteHeader(http.StatusNoContent)
	}))
	defer upstream.Close()
	target, _ := url.Parse(upstream.URL)
	review := M{"status": "pending"}
	coach := M{"id": "coach", "role": "coach", "lineId": "identity", "coach": M{}, "review": review}
	a := App{upstream: target, db: M{"users": []M{coach}}, sessions: map[string]M{
		"test-session": {"role": "coach", "userId": "coach", "lineId": "identity", "expires": time.Now().Add(time.Hour).UnixMilli()},
	}}
	call := func(signedIn bool) string {
		r := httptest.NewRequest(http.MethodGet, "/api/account/phone", nil)
		r.Header.Set("X-Svoy-Approved-Phone-Account", "forged")
		r.Header.Set("X-Svoy-Android-Client", "coach")
		if signedIn {
			r.AddCookie(&http.Cookie{Name: "aspart_coach", Value: "test-session"})
		}
		response := httptest.NewRecorder()
		a.proxyAccount(&Request{Request: r, W: response, Path: r.URL.Path, Coach: true})
		return response.Header().Get("X-Test-Approval")
	}
	if got := call(true); got != "identity" {
		t.Fatalf("pending coach did not receive identity header %q", got)
	}
	review["status"] = "approved"
	if got := call(false); got != "" {
		t.Fatalf("unsigned request received approval header %q", got)
	}
	if got := call(true); got != "identity" {
		t.Fatalf("approved coach received header %q", got)
	}
	review["status"] = "archived"
	if got := call(true); got != "" {
		t.Fatalf("archived coach retained approval %q", got)
	}
}

func TestPhoneBrowserRequestsRejected(t *testing.T) {
	a := App{}
	for _, browser := range []bool{false, true} {
		r := httptest.NewRequest(http.MethodGet, "/api/account/phone", nil)
		if browser {
			r.Header.Set("X-Svoy-Android-Client", "coach")
			r.Header.Set("Sec-Fetch-Site", "same-origin")
		}
		response := httptest.NewRecorder()
		a.proxyAccount(&Request{Request: r, W: response, Path: r.URL.Path, Coach: true})
		if response.Code != http.StatusForbidden {
			t.Fatalf("browser status %d", response.Code)
		}
	}
}

func TestPhoneProxyAthleteIdentity(t *testing.T) {
	upstream := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("X-Approval", r.Header.Get("X-Svoy-Approved-Phone-Account"))
		w.WriteHeader(204)
	}))
	defer upstream.Close()
	dest, _ := url.Parse(upstream.URL)
	athlete := M{"id": "a", "role": "athlete", "lineId": "qa"}
	a := App{upstream: dest, db: M{"users": []M{athlete}}, sessions: map[string]M{"signed": {"userId": "a", "lineId": "qa", "role": "athlete", "expires": time.Now().Add(time.Hour).UnixMilli()}}}
	for _, tc := range []struct {
		client, cookie, want string
		banned               bool
	}{
		{"athlete", "signed", "qa", false}, {"coach", "signed", "", false}, {"athlete", "", "", false}, {"athlete", "signed", "", true},
	} {
		athlete["banned"] = tc.banned
		r := httptest.NewRequest("GET", "/api/account/phone", nil)
		r.Header.Set("X-Svoy-Android-Client", tc.client)
		r.Header.Set("X-Svoy-Approved-Phone-Account", "forged")
		r.AddCookie(&http.Cookie{Name: "aspart", Value: tc.cookie})
		w := httptest.NewRecorder()
		a.proxyAccount(&Request{Request: r, W: w, Path: r.URL.Path})
		if got := w.Header().Get("X-Approval"); got != tc.want {
			t.Fatalf("approval=%q want %q", got, tc.want)
		}
	}
}
