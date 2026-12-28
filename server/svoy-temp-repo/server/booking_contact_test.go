package main

import (
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"net/url"
	"strings"
	"testing"
	"time"
)

func TestVerifiedPhoneVisibleOnlyToConfirmedAthlete(t *testing.T) {
	t.Setenv("SVOY_MODERATION_SECRET", "test-only-secret-at-least-32-characters")
	calls := 0
	upstream := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		calls++
		var data M
		if r.URL.Path != "/internal/moderation/account" || json.NewDecoder(r.Body).Decode(&data) != nil ||
			data["action"] != "verified-phone" || data["id"] != "trainer-identity" {
			w.WriteHeader(400)
			return
		}
		_, _ = w.Write([]byte(`{"phone":"79990000001"}`))
	}))
	defer upstream.Close()
	authURL, _ := url.Parse(upstream.URL)
	booking := M{"id": "test", "coachId": "coach", "athleteId": "athlete", "status": "confirmed",
		"time": time.Now().Add(time.Hour).Format(time.RFC3339)}
	app := App{upstream: authURL, httpClient: upstream.Client(), db: M{
		"bookings": []M{booking}, "users": []M{{"id": "coach", "lineId": "trainer-identity", "role": "coach"}},
	}}
	request := func(id, role string) *Request {
		return &Request{Request: httptest.NewRequest(http.MethodPost, "/api/booking-contact", nil),
			W: httptest.NewRecorder(), Path: "/api/booking-contact", User: M{"id": id, "role": role}, Input: M{"id": "test"}}
	}
	expectBookingError(t, 404, func() { app.handleBookings(request("stranger", "athlete")) })
	expectBookingError(t, 403, func() { app.handleBookings(request("coach", "coach")) })
	booking["status"] = "pending"
	expectBookingError(t, 404, func() { app.handleBookings(request("athlete", "athlete")) })
	if calls != 0 {
		t.Fatal("looked up contact without a confirmed booking")
	}
	booking["status"] = "confirmed"
	allowed := request("athlete", "athlete")
	app.handleBookings(allowed)
	if !strings.Contains(allowed.W.(*httptest.ResponseRecorder).Body.String(), "79990000001") {
		t.Fatal("missing authorized contact")
	}
}
