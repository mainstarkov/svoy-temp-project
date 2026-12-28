package main

import (
	"encoding/json"
	"net/http/httptest"
	"testing"
	"time"
)

func TestPhoneWeek(t *testing.T) {
	now := time.Now()
	data := M{"steps": []any{nil, nil, nil, 0., 12., 34., 25.}, "day": now.In(moscow).Format("2006-01-02"), "owner": "other"}
	if week := activityWeek(data, now); week["owner"] != nil || week["day"] != data["day"] {
		t.Fatal(week)
	}
	for _, bad := range []any{-1., 1.5, "100", 300000.} {
		func() {
			defer func() {
				if recover() == nil {
					t.Error(bad)
				}
			}()
			data["steps"].([]any)[4] = bad
			activityWeek(data, now)
		}()
	}
}

func TestWeekAcrossRoles(t *testing.T) {
	a := &App{db: M{"users": []M{{"id": "a", "role": "athlete"}, {"id": "c", "role": "coach"}}}, stateFile: t.TempDir() + "/data.json"}
	week := func(user string, input M) M {
		method := "GET"
		if input != nil {
			method = "POST"
		}
		rec := httptest.NewRecorder()
		a.phoneWeek(&Request{Request: httptest.NewRequest(method, "/api/activity/week", nil), W: rec, Coach: user == "c", User: a.userByID(user), Input: input})
		var data M
		if err := json.Unmarshal(rec.Body.Bytes(), &data); err != nil {
			t.Fatal(err)
		}
		return data
	}
	for _, u := range []string{"a", "c"} {
		week(u, M{"day": time.Now().In(moscow).Format("2006-01-02"), "steps": []any{100., nil, 2., 4., 5., 8., 0.}})
		other := "a"
		if u == "a" {
			other = "c"
		}
		if week(u, nil)["week"] == nil || week(other, nil)["week"] != nil {
			t.Fatal("weekly totals must be private")
		}
		week(u, M{"clear": true})
		if week(u, nil)["week"] != nil {
			t.Fatal("not cleared")
		}
	}
}
