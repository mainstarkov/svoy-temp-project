package main

import "time"

// Only daily aggregates are accepted. Never use phone reports for rankings.
func activityWeek(input M, now time.Time) M {
	day, err := time.ParseInLocation("2006-01-02", str(input["day"]), moscow)
	values, ok := input["steps"].([]any)
	if err != nil || day.Before(now.AddDate(0, 0, -8)) || day.After(now.Add(24*time.Hour)) || !ok || len(values) != 7 {
		fail(400, "Проверьте дату и неделю в приложении")
	}
	seen := false
	for _, v := range values {
		if v == nil {
			continue
		}
		n, ok := v.(float64)
		if !ok || n < 0 || n > 250000 || n != float64(int(n)) {
			fail(400, "Некорректное число шагов")
		}
		seen = true
	}
	if !seen {
		fail(400, "Нет данных за неделю")
	}
	return M{"day": input["day"], "steps": values, "updated": now.UnixMilli()}
}
func (a *App) phoneWeek(c *Request) {
	if c.User == nil || c.User["role"] != c.role() {
		fail(403, "Войдите в свой профиль")
	}
	c.W.Header().Set("Cache-Control", "private, no-store")
	if c.Method == "GET" {
		c.json(M{"week": c.User["phoneWeek"]}, 200)
		return
	}
	u := copyMap(c.User)
	if c.Input["clear"] == true {
		delete(u, "phoneWeek")
	} else {
		u["phoneWeek"] = activityWeek(c.Input, time.Now())
	}
	a.replaceUser(u)
	c.json(M{"ok": true}, 200)
}
