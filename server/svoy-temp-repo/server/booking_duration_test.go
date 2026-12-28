package main

import (
	"testing"
	"time"
)

func TestShortTrainingRespectsRecoveryAndGroupDuration(t *testing.T) {
	start := time.Date(2026, 12, 14, 10, 0, 0, 0, moscow)
	slot := func(offset, duration int, athlete string) M {
		return M{"athleteId": athlete, "coachId": "coach", "group": true, "status": "confirmed",
			"durationMinutes": duration, "time": start.Add(time.Duration(offset) * time.Minute).Format(time.RFC3339)}
	}
	booking := slot(0, 30, "athlete")
	app := App{db: M{"bookings": []M{booking}}}
	if !app.slotOccupied(slot(50, 90, "other")) || app.slotOccupied(slot(60, 90, "other")) {
		t.Fatal("expected 30 minutes of recovery after the 30-minute training")
	}
	if app.slotOccupied(slot(0, 30, "other")) || !app.slotOccupied(slot(0, 90, "other")) {
		t.Fatal("group sessions must match both start time and duration")
	}
	if !activeVisit(booking, start.Add(29*time.Minute)) || activeVisit(booking, start.Add(30*time.Minute)) {
		t.Fatal("QR validity must follow the booked duration")
	}
	booking["checkedAt"] = start.UnixMilli()
	if !truth(lessonState(booking, start.Add(30*time.Minute).UnixMilli())["finished"]) {
		t.Fatal("short training should be finished after 30 minutes")
	}
}

func TestHourlyTrainingDuration(t *testing.T) {
	for _, minutes := range []int{30, 60, 90, 120} {
		if requestedBookingDuration(M{"durationMinutes": minutes}) != minutes {
			t.Fatalf("unexpected duration for %d", minutes)
		}
	}
	if requestedBookingDuration(M{}) != 120 {
		t.Fatal("legacy booking duration must stay 120 minutes")
	}
}
