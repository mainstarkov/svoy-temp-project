package main

import (
	"path/filepath"
	"testing"
	"time"
)

func TestLessonFeedback(t *testing.T) {
	b := M{"id": "test", "coachId": "c", "athleteId": "a", "time": time.Now().Add(time.Minute).Format(time.RFC3339), "status": "confirmed"}
	a := App{db: M{"bookings": []M{b}, "visitKey": randomHex()}, stateFile: filepath.Join(t.TempDir(), "state.json")}
	u, c := M{"role": "athlete", "id": "a"}, M{"role": "coach", "id": "c"}
	in := M{"id": "test", "stars": 5, "text": " Отлично "}
	rate := func() { a.lessonAction(u, in, false) }
	expectBookingError(t, 409, rate)
	a.checkVisit(c, M{"id": "test", "code": visitCode(str(a.db["visitKey"]), b)})
	v := a.visits(u, c)[0]
	if !truth(v["startedAt"]) || truth(v["finished"]) {
		t.Fatal(v)
	}
	expectBookingError(t, 409, rate)
	expectBookingError(t, 403, func() { a.lessonAction(u, in, true) })
	a.lessonAction(c, in, true)
	if !truth(a.visits(u, c)[0]["finished"]) {
		t.Fatal("missing prompt")
	}
	expectBookingError(t, 403, func() { a.lessonAction(c, in, false) })
	for _, n := range []any{0, 6, 3.5} {
		in["stars"] = n
		expectBookingError(t, 400, rate)
	}
	in["stars"] = 5
	rate()
	expectBookingError(t, 409, rate)
	r := a.reviews("c")
	if num(r["average"]) != 5 || len(rows(r["items"])) != 1 || rows(r["items"])[0]["text"] != "Отлично" || !truth(a.visits(u, c)[0]["rated"]) {
		t.Fatal(r)
	}
	b["checkedAt"] = nowMS() - (2 * time.Hour).Milliseconds()
	if !truth(lessonState(b, nowMS())["finished"]) {
		t.Fatal("auto finish")
	}
}
