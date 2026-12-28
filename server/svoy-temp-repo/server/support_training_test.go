package main

import (
	"net/http"
	"net/http/httptest"
	"net/url"
	"path/filepath"
	"testing"
	"time"
)

func TestSupportTrainingKeepsDetailsButRemovesScannedQR(t *testing.T) {
	t.Setenv("SVOY_MODERATION_SECRET", "test-only-secret-at-least-32-characters")
	auth := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, _ *http.Request) {
		_, _ = w.Write([]byte(`{"phone":"+79990000001"}`))
	}))
	defer auth.Close()
	upstream, err := url.Parse(auth.URL)
	if err != nil {
		t.Fatal(err)
	}
	booking := M{"id": "confirmed", "coachId": "coach", "athleteId": "athlete", "status": "confirmed", "time": time.Now().Add(time.Minute).Format(time.RFC3339)}
	app := App{upstream: upstream, httpClient: auth.Client(), stateFile: filepath.Join(t.TempDir(), "state.json"), db: M{
		"bookings": []M{booking, {"id": "pending", "athleteId": "athlete", "status": "pending"}},
		"users":    []M{{"id": "coach", "lineId": "verified-coach", "role": "coach", "name": "Имя Отчество Фамилия"}},
	}}
	request := &Request{Request: httptest.NewRequest(http.MethodGet, "/api/support", nil), User: M{"id": "stranger", "role": "athlete"}}
	if cards := app.supportTrainingCards(request); len(cards) != 0 {
		t.Fatalf("unrelated athlete received %d bookings", len(cards))
	}
	request.User["id"] = "athlete"
	cards := app.supportTrainingCards(request)
	if len(cards) != 1 || str(cards[0]["qr"]) == "" || cards[0]["coachPhone"] != "+79990000001" {
		t.Fatal("confirmed card is missing its QR code or coach contact")
	}
	app.checkVisit(M{"id": "coach", "role": "coach"}, M{"id": "confirmed", "code": visitCode(str(app.db["visitKey"]), booking)})
	auth.Close()
	afterScan := app.supportTrainingCards(request)[0]
	if afterScan["qr"] != nil || afterScan["checked"] != true || afterScan["finished"] != false ||
		afterScan["coachPhone"] != cards[0]["coachPhone"] || afterScan["coachName"] != cards[0]["coachName"] || afterScan["time"] != booking["time"] {
		t.Fatal("scan must remove the QR while keeping the booking details")
	}
	app.lessonAction(M{"id": "coach", "role": "coach"}, M{"id": "confirmed"}, true)
	if finished := app.supportTrainingCards(request)[0]; finished["finished"] != true || finished["qr"] != nil {
		t.Fatal("completed card must be ready for rating without exposing a QR")
	}
}
