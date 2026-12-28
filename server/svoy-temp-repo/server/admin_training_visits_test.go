package main

import (
	"net/http"
	"net/http/httptest"
	"path/filepath"
	"testing"
	"time"
)

func TestAdminConversationShowsNamedQRWhileItIsActive(t *testing.T) {
	booking := M{"id": "booking", "athleteId": "athlete", "coachId": "coach", "status": "confirmed",
		"time": time.Now().Add(time.Minute).Format(time.RFC3339)}
	app := App{stateFile: filepath.Join(t.TempDir(), "state.json"), db: M{
		"bookings":      []M{booking},
		"users":         []M{{"id": "coach", "name": "Имя Отчество Фамилия"}, {"id": "athlete", "role": "athlete"}},
		"conversations": []M{{"athleteId": "athlete", "coachId": "coach"}},
	}}
	path := "/api/moderation/conversation?athlete=athlete&peer=coach"
	request := &Request{Request: httptest.NewRequest(http.MethodGet, path, nil), W: httptest.NewRecorder(),
		Path: "/api/moderation/conversation"}
	expectBookingError(t, 403, func() { app.readModeration(request) })
	request.Admin = true
	app.readModeration(request)
	if request.W.Header().Get("Cache-Control") != "no-store" {
		t.Fatal("admin response containing a QR must not be cached")
	}
	cards := app.adminTrainingVisits("athlete", "coach")
	if len(cards) != 1 || cards[0]["coachName"] != "Имя Отчество Фамилия" || str(cards[0]["qr"]) == "" {
		t.Fatal("expected named QR card")
	}
	if len(app.adminTrainingVisits("other", "coach")) != 0 {
		t.Fatal("returned a booking from another conversation")
	}
	app.checkVisit(M{"id": "coach", "role": "coach"}, M{"id": "booking", "code": visitCode(str(app.db["visitKey"]), booking)})
	card := app.adminTrainingVisits("athlete", "coach")[0]
	if card["qr"] != nil || card["checked"] != true {
		t.Fatal("QR must be removed after scanning")
	}
}
