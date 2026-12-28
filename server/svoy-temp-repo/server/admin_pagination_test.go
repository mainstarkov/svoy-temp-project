package main

import (
	"encoding/json"
	"fmt"
	"testing"
)

func TestAdminCoachPagination(t *testing.T) {
	users := []M{}
	for i := 1; i <= 25; i++ {
		users = append(users, M{"id": fmt.Sprintf("coach-%02d", i), "lineId": fmt.Sprintf("identity-%02d", i),
			"profileNumber": i, "role": "coach", "name": fmt.Sprintf("Тренер %02d", i),
			"isDemo": true, "coach": M{"sport": "Бокс"}, "review": M{"status": "pending"}})
	}
	for i := 26; i <= 29; i++ {
		users = append(users, M{"id": fmt.Sprintf("athlete-%02d", i), "lineId": fmt.Sprintf("identity-%02d", i),
			"profileNumber": i, "role": "athlete", "name": "Спортсмен"})
	}
	a := &App{db: M{"users": users}}
	request := func(path string, admin bool, code int) M {
		t.Helper()
		raw := chatTestCall(t, a, "GET", path, nil, admin, nil, code)
		if code != 200 {
			return nil
		}
		var data M
		if err := json.Unmarshal([]byte(raw), &data); err != nil {
			t.Fatal(err)
		}
		return data
	}
	request("/api/moderation?view=reviews&page=1", false, 403)
	for _, test := range []struct {
		page, count int
		first       string
	}{{1, 10, "coach-01"}, {2, 10, "coach-11"}, {3, 5, "coach-21"}, {999, 5, "coach-21"}} {
		data := request(fmt.Sprintf("/api/moderation?view=reviews&page=%d", test.page), true, 200)
		queue := rows(data["queue"])
		if len(queue) != test.count || int(num(data["total"])) != 25 || int(num(data["pages"])) != 3 || str(obj(queue[0]["profile"])["id"]) != test.first {
			t.Fatalf("wrong review page %d: %#v", test.page, data)
		}
	}
	data := request("/api/moderation?view=users&role=coach&page=2&order=desc", true, 200)
	items := rows(data["users"])
	if len(items) != 10 || num(data["total"]) != 25 || str(items[0]["id"]) != "coach-15" {
		t.Fatalf("wrong filtered user page: %#v", data)
	}
	data = request("/api/moderation?view=users&role=coach&q=Тренер+25", true, 200)
	items = rows(data["users"])
	if len(items) != 1 || str(items[0]["id"]) != "coach-25" {
		t.Fatalf("search lost: %#v", data)
	}
	data = request("/api/moderation?view=users&role=athlete&status=pending&page=3", true, 200)
	if len(rows(data["users"])) != 0 || num(data["page"]) != 1 || num(data["total"]) != 0 {
		t.Fatalf("status or role filter is inconsistent: %#v", data)
	}
	data = request("/api/moderation?view=users&role=coach&status=pending&page=999", true, 200)
	if len(rows(data["users"])) != 5 || num(data["page"]) != 3 || num(data["pendingCount"]) != 25 {
		t.Fatalf("pending filter or page clamping lost: %#v", data)
	}
	data = request("/api/moderation?queueLimit=5", true, 200)
	if len(rows(data["queue"])) != 5 || num(data["queueTotal"]) != 25 {
		t.Fatalf("wrong overview queue: %#v", data)
	}
	data = request("/api/moderation?queueLimit=0", true, 200)
	if len(rows(data["queue"])) != 0 || num(data["queueTotal"]) != 25 {
		t.Fatalf("wrong empty queue: %#v", data)
	}
	// Older clients retain the legacy route until they are updated.
	data = request("/api/moderation", true, 200)
	if len(rows(data["queue"])) != 25 {
		t.Fatal("legacy client queue was truncated")
	}
	// After moderation removes the final item, an already-open last page must
	// be clamped to a valid page rather than remaining empty.
	a.db["users"] = users[:20]
	data = request("/api/moderation?view=reviews&page=3", true, 200)
	if num(data["page"]) != 2 || len(rows(data["queue"])) != 10 {
		t.Fatalf("stale page was not clamped: %#v", data)
	}
	for _, count := range []int{0, 10, 11, 21} {
		a.db["users"] = users[:count]
		data = request("/api/moderation?view=reviews&page=invalid", true, 200)
		if num(data["page"]) != 1 || int(num(data["pages"])) != max(1, (count+9)/10) || len(rows(data["queue"])) != min(count, 10) {
			t.Fatalf("wrong boundary %d: %#v", count, data)
		}
	}
}
