package main

import (
	"sort"
	"strings"
	"time"
)

func lessonState(b M, now int64) M {
	if b["status"] != "confirmed" || !truth(b["checkedAt"]) {
		return nil
	}
	start := int64(num(b["checkedAt"]))
	end := start + (time.Duration(bookingDuration(b)) * time.Minute).Milliseconds()
	if truth(b["finishedAt"]) {
		end = int64(num(b["finishedAt"]))
	}
	return M{"startedAt": start, "endAt": end, "finished": now >= end, "rated": b["feedback"] != nil}
}
func (a *App) lessonAction(user, input M, finish bool) {
	records := append([]M{}, rows(a.db["bookings"])...)
	for i, b := range records {
		if input["id"] != b["id"] {
			continue
		}
		if finish && (user["role"] != "coach" || user["id"] != b["coachId"]) || !finish && (user["role"] != "athlete" || user["id"] != b["athleteId"]) {
			fail(403, "Нет доступа к занятию")
		}
		now := nowMS()
		state := lessonState(b, now)
		if state == nil {
			fail(409, "Занятие ещё не началось или отменено")
		}
		item := copyMap(b)
		if finish {
			if truth(state["finished"]) {
				fail(409, "Занятие уже завершено")
			}
			item["finishedAt"] = now
		} else {
			if !truth(state["finished"]) || truth(state["rated"]) {
				fail(409, "Оценить можно один раз после занятия")
			}
			stars := num(input["stars"])
			body := strings.TrimSpace(str(input["text"]))
			if !integer(input["stars"]) || stars < 1 || stars > 5 || chatTextLength(body) > 1000 {
				fail(400, "Выберите от 1 до 5 звёзд. Отзыв до 1000 символов.")
			}
			item["feedback"] = M{"stars": int(stars), "text": body, "at": now}
		}
		records[i] = item
		next := copyMap(a.db)
		next["bookings"] = records
		a.save(next)
		a.signalChat(str(b["coachId"]), str(b["athleteId"]))
		return
	}
	fail(404, "Занятие не найдено")
}
func (a *App) reviews(id string) M {
	entries := []M{}
	total := 0
	for _, b := range rows(a.db["bookings"]) {
		if b["coachId"] != id || b["status"] != "confirmed" || b["feedback"] == nil {
			continue
		}
		f := obj(b["feedback"])
		total += int(num(f["stars"]))
		entries = append(entries, M{"stars": f["stars"], "text": f["text"], "at": f["at"]})
	}
	sort.SliceStable(entries, func(i, j int) bool { return num(entries[i]["at"]) > num(entries[j]["at"]) })
	return M{"items": entries, "average": float64(total) / float64(max(1, len(entries)))}
}
