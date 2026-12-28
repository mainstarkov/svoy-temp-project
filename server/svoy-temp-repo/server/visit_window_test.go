package main

import (
	"path/filepath"
	"testing"
	"time"
)

func TestVisitQRWindowBoundary(t *testing.T) {
	start := time.Date(2026, time.December, 15, 12, 0, 0, 0, moscow)
	booking := M{"status": "confirmed", "time": start.Format(time.RFC3339), "durationMinutes": 60}
	for _, tc := range []struct {
		name string
		now  time.Time
		want bool
	}{
		{"early", start.Add(-5*time.Minute - time.Nanosecond), false},
		{"opens", start.Add(-5 * time.Minute), true},
		{"start", start, true},
		{"just before end", start.Add(time.Hour - time.Nanosecond), true},
		{"end", start.Add(time.Hour), false},
	} {
		t.Run(tc.name, func(t *testing.T) {
			if got := visitQRAvailable(booking, tc.now.UTC()); got != tc.want {
				t.Fatalf("visitQRAvailable = %t, want %t", got, tc.want)
			}
		})
	}
	for _, status := range []string{"pending", "cancelled", "rejected"} {
		booking["status"] = status
		if visitQRAvailable(booking, start) {
			t.Fatalf("%s booking must not allow check-in", status)
		}
	}
	booking["status"], booking["time"] = "confirmed", "not-a-date"
	if visitQRAvailable(booking, start) {
		t.Fatal("invalid date must not allow check-in")
	}
}

func TestFutureVisitDetailsRemainButQRCodeAndScanAreBlocked(t *testing.T) {
	start := time.Now().Add(30 * time.Minute).Truncate(time.Second)
	b := M{"id": "booking", "time": start.Format(time.RFC3339), "athleteId": "athlete", "coachId": "coach", "status": "confirmed"}
	key := "test-only-key"
	a := App{db: M{"bookings": []M{b}, "visitKey": key}, stateFile: filepath.Join(t.TempDir(), "state.json")}
	athlete, coach := M{"id": "athlete", "role": "athlete"}, M{"id": "coach", "role": "coach"}
	cards := a.visits(athlete, coach)
	if len(cards) != 1 || truth(cards[0]["qr"]) || !truth(cards[0]["qrPending"]) || int64(num(cards[0]["qrAvailableAt"])) != start.Add(-5*time.Minute).UnixMilli() {
		t.Fatalf("future visit must remain visible without QR: %#v", cards)
	}
	coachCards := a.visits(coach, athlete)
	if len(coachCards) != 1 || !truth(coachCards[0]["qrPending"]) || truth(coachCards[0]["qr"]) {
		t.Fatalf("coach must see the pending window without a QR: %#v", coachCards)
	}
	// A previously obtained code, including one saved before a reschedule,
	// must not be usable early even when its signature is correct.
	expectBookingError(t, 409, func() { a.checkVisit(coach, M{"id": "booking", "code": visitCode(key, b)}) })
	if truth(rows(a.db["bookings"])[0]["checkedAt"]) {
		t.Fatal("early scan was recorded")
	}
	if card := a.visitCard(b, true); truth(card["qr"]) {
		t.Fatal("direct card generation must respect the window")
	}

	// Once in the window, the same participant receives a QR and the coach
	// can check in exactly once.
	b["time"] = time.Now().Add(time.Minute).Format(time.RFC3339)
	cards = a.visits(athlete, coach)
	if len(cards) != 1 || !truth(cards[0]["qr"]) || truth(cards[0]["qrPending"]) {
		t.Fatalf("expected available QR: %#v", cards)
	}
	input := M{"id": "booking", "code": visitCode(key, b)}
	a.checkVisit(coach, input)
	expectBookingError(t, 409, func() { a.checkVisit(coach, input) })
	if truth(a.visits(athlete, coach)[0]["qr"]) {
		t.Fatal("used code must not be displayed")
	}
}
