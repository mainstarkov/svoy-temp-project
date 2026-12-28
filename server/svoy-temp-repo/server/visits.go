package main

import (
	"crypto/hmac"
	"crypto/sha256"
	"encoding/base64"
	qr "github.com/skip2/go-qrcode"
	"time"
)

func validSlot(t time.Time) bool {
	t = t.In(moscow)
	m := 60*t.Hour() + t.Minute() - 480
	return m >= 0 && m <= 750 && m%10 == 0 && t.Second() == 0 && t.Nanosecond() == 0
}
func requireSlot(t time.Time) {
	if !validSlot(t) {
		fail(400, "Выберите время из расписания")
	}
}
func visitCode(key string, b M) string {
	mac := hmac.New(sha256.New, []byte(key))
	mac.Write([]byte(str(b["id"]) + "|" + str(b["time"]) + "|" + str(b["coachId"])))
	return "svtp:" + base64.RawURLEncoding.EncodeToString(mac.Sum(nil))
}
func bookingDuration(b M) int {
	switch minutes := int(num(b["durationMinutes"])); minutes {
	case 30, 60, 90:
		return minutes
	default:
		return 120
	}
}

func requestedBookingDuration(input M) int {
	if value, supplied := input["durationMinutes"]; supplied {
		if !integer(value) || (num(value) != 30 && num(value) != 60 && num(value) != 90 && num(value) != 120) {
			fail(400, "Выберите 30, 60, 90 или 120 минут")
		}
	}
	return bookingDuration(input)
}

func activeVisit(b M, now time.Time) bool {
	return b["status"] == "confirmed" && now.Before(bookingTime(b["time"]).Add(time.Duration(bookingDuration(b))*time.Minute))
}

// Booking details remain visible in advance, but attendance is only valid
// from five minutes before the scheduled start until the end of the session.
func visitQRAvailable(b M, now time.Time) bool {
	start := bookingTime(b["time"])
	return !start.IsZero() && activeVisit(b, now) && !now.Before(start.Add(-5*time.Minute))
}
func (a *App) visits(user, peer M) []M {
	out := []M{}
	var latestRated M
	for _, b := range rows(a.db["bookings"]) {
		athlete := user["role"] == "athlete" && b["athleteId"] == user["id"] && b["coachId"] == peer["id"]
		coach := user["role"] == "coach" && b["coachId"] == user["id"] && b["athleteId"] == peer["id"]
		if !(athlete || coach) {
			continue
		}
		if lesson := lessonState(b, nowMS()); lesson != nil {
			if coach && truth(lesson["finished"]) {
				continue
			}
			lesson["checked"] = true
			lesson["time"] = b["time"]
			lesson["id"] = b["id"]
			lesson["group"] = b["group"] == true
			lesson["durationMinutes"] = bookingDuration(b)
			if athlete && truth(lesson["finished"]) && truth(lesson["rated"]) {
				if latestRated == nil || num(lesson["endAt"]) > num(latestRated["endAt"]) {
					latestRated = lesson
				}
				continue
			}
			out = append(out, lesson)
			continue
		}
		if !activeVisit(b, time.Now()) {
			continue
		}
		out = append(out, a.visitCard(b, athlete))
	}
	if latestRated != nil {
		out = append(out, latestRated)
	}
	return out
}
func (a *App) visitCard(booking M, showQR bool) M {
	card := M{"id": booking["id"], "time": booking["time"], "checked": truth(booking["checkedAt"]), "durationMinutes": bookingDuration(booking)}
	if lesson := lessonState(booking, nowMS()); lesson != nil {
		for key, value := range lesson {
			card[key] = value
		}
		return card
	}
	start := bookingTime(booking["time"])
	now := time.Now()
	if !visitQRAvailable(booking, now) {
		if activeVisit(booking, now) && !start.IsZero() && now.Before(start.Add(-5*time.Minute)) {
			card["qrPending"] = true
			card["qrAvailableAt"] = start.Add(-5 * time.Minute).UnixMilli()
		}
		return card
	}
	if !showQR {
		return card
	}
	if !truth(a.db["visitKey"]) {
		next := copyMap(a.db)
		next["visitKey"] = randomHex()
		a.save(next)
	}
	png, err := qr.Encode(visitCode(str(a.db["visitKey"]), booking), qr.Medium, 300)
	if err != nil {
		panic(err)
	}
	card["qr"] = base64.StdEncoding.EncodeToString(png)
	return card
}

func (a *App) checkVisit(user, input M) {
	records := append([]M{}, rows(a.db["bookings"])...)
	for i, b := range records {
		if user["role"] != "coach" || user["id"] != b["coachId"] || input["id"] != b["id"] {
			continue
		}
		now := time.Now()
		if !activeVisit(b, now) || truth(b["checkedAt"]) {
			fail(409, "Посещение уже отмечено или запись закрыта")
		}
		if !visitQRAvailable(b, now) {
			fail(409, "QR-код доступен за 5 минут до начала тренировки")
		}
		key := str(a.db["visitKey"])
		if key == "" || !hmac.Equal([]byte(visitCode(key, b)), []byte(str(input["code"]))) {
			fail(400, "Код не подходит к этой тренировке")
		}
		records[i] = copyMap(b)
		records[i]["checkedAt"] = nowMS()
		next := copyMap(a.db)
		next["bookings"] = records
		a.save(next)
		a.signalChat(str(b["coachId"]), str(b["athleteId"]))
		return
	}
	fail(403, "Запись недоступна")
}
func (a *App) available(b M) {
	if a.slotOccupied(b) {
		fail(409, "Время занято. Выберите другой интервал.")
	}
}

func (a *App) slotOccupied(b M) bool {
	t := bookingTime(b["time"])
	for _, o := range rows(a.db["bookings"]) {
		if !sameGroup(b, o) && o["status"] == "confirmed" && (b["coachId"] == o["coachId"] || b["athleteId"] == o["athleteId"]) {
			otherStart := bookingTime(o["time"])
			end := t.Add(time.Duration(bookingDuration(b)+30) * time.Minute)
			otherEnd := otherStart.Add(time.Duration(bookingDuration(o)+30) * time.Minute)
			if t.Before(otherEnd) && otherStart.Before(end) {
				return true
			}
		}
	}
	return false
}

// A group is one coach's session at an exact start, with separate attendance per athlete.
func sameGroup(b, o M) bool {
	return b["group"] == true && o["group"] == true && b["coachId"] == o["coachId"] && b["athleteId"] != o["athleteId"] && bookingDuration(b) == bookingDuration(o) && bookingTime(b["time"]).Equal(bookingTime(o["time"]))
}
