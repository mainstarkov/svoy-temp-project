package main

import (
	"net/http"
	"net/http/httptest"
	"net/url"
	"path/filepath"
	"strings"
	"testing"
	"time"
)

func TestAdminAccountsWithoutProfiles(t *testing.T) {
	const secret = "test-only-secret-at-least-32-characters"
	t.Setenv("SVOY_MODERATION_SECRET", secret)
	t.Setenv("ADMIN_APP_URL", "")
	t.Setenv("NODE_ENV", "")
	entered, release := make(chan struct{}), make(chan struct{})
	upstream := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.Header.Get("Authorization") != "Bearer "+secret {
			http.Error(w, "forbidden", 403)
			return
		}
		close(entered)
		<-release
		w.Header().Set("Content-Type", "application/json")
		_, _ = w.Write([]byte(`{"accounts":[{"id":"person","email":"with@example.com"},{"id":"orphan","email":"without@example.com","totpBox":"secret"}],"pages":1}`))
	}))
	defer upstream.Close()
	endpoint, _ := url.Parse(upstream.URL)
	a := &App{db: M{"users": []M{{"id": "u1", "lineId": "person", "profileNumber": 1}}}, upstream: endpoint, httpClient: upstream.Client(), admins: map[string]bool{"administrator": true}, sessions: map[string]M{"fixture": {"lineId": "administrator", "role": "athlete", "expires": float64(time.Now().Add(time.Minute).UnixMilli())}}}
	path := "http://example.test/api/moderation?view=accounts"
	unauthorized := httptest.NewRecorder()
	a.ServeHTTP(unauthorized, httptest.NewRequest("GET", path, nil))
	if unauthorized.Code != 403 {
		t.Fatalf("unexpected unauthorized status: %d", unauthorized.Code)
	}
	req := httptest.NewRequest("GET", path, nil)
	req.AddCookie(&http.Cookie{Name: "aspart", Value: "fixture"})
	w := httptest.NewRecorder()
	done := make(chan struct{})
	go func() { defer close(done); a.ServeHTTP(w, req) }()
	<-entered
	lockAvailable := make(chan struct{})
	go func() { a.mu.Lock(); a.mu.Unlock(); close(lockAvailable) }()
	select {
	case <-lockAvailable:
	case <-time.After(time.Second):
		close(release)
		<-done
		t.Fatal("account provider request held the site mutex")
	}
	close(release)
	<-done
	if w.Code != 200 {
		t.Fatalf("unexpected admin status %d: %s", w.Code, w.Body)
	}
	result := w.Body.String()
	if strings.Contains(result, "with@example.com") || strings.Contains(result, "secret") || !strings.Contains(result, "without@example.com") {
		t.Fatalf("wrong or unsafe account list: %s", result)
	}
}

func TestAdminProfileEditingAndProtection(t *testing.T) {
	athlete := M{"id": "athlete", "lineId": "person", "role": "athlete", "profileNumber": 12, "firstName": "Анна", "lastName": "Иванова", "goal": "Сила", "birthYear": 1999, "birthDate": "1999-02-12"}
	coach := M{"id": "coach", "lineId": "trainer", "role": "coach", "profileNumber": 13, "coach": M{"firstName": "Иван", "lastName": "Петров", "sport": "Бокс", "years": 5, "price": 2000}}
	admin := M{"id": "primary-profile", "lineId": "primary-identity", "role": "athlete", "profileNumber": 1, "firstName": "Главный", "lastName": "Администратор"}
	a := &App{db: M{"users": []M{athlete, coach, admin}}, admins: map[string]bool{"primary-identity": true}, stateFile: filepath.Join(t.TempDir(), "state.json")}
	edit := "/api/moderation/profile-details"
	base := M{"id": "athlete", "firstName": "Анна", "lastName": "Иванова", "patronymic": "", "goal": "Выносливость", "preparation": "Начинающий", "birthYear": 2000}
	chatTestCall(t, a, "POST", edit, nil, false, base, 403)
	chatTestCall(t, a, "POST", edit, nil, true, base, 200)
	got := a.userByID("athlete")
	if got["goal"] != "Выносливость" || got["preparation"] != "Начинающий" || num(got["birthYear"]) != 2000 {
		t.Fatalf("athlete fields not saved: %#v", got)
	}
	if _, exists := got["birthDate"]; exists {
		t.Fatalf("changing only the year left a conflicting full birth date: %#v", got)
	}
	if data := chatTestCall(t, a, "GET", "/api/moderation?view=user&id=athlete", nil, true, nil, 200); !strings.Contains(data, "Начинающий") || !strings.Contains(data, "2000") {
		t.Fatalf("edited fields absent from detail response: %s", data)
	}
	bad := M{"id": "coach", "firstName": "Иван", "lastName": "Петров", "sport": "Бег", "price": -1}
	chatTestCall(t, a, "POST", edit, nil, true, bad, 400)
	if obj(a.userByID("coach")["coach"])["sport"] != "Бокс" {
		t.Fatal("invalid request partially changed profile")
	}
	good := M{"id": "coach", "firstName": "Иван", "lastName": "Петров", "sport": "Бег", "price": 2500, "years": 7, "skills": "Бег на длинные дистанции"}
	chatTestCall(t, a, "POST", edit, nil, true, good, 200)
	updated := obj(a.userByID("coach")["coach"])
	if updated["sport"] != "Бег" || num(updated["price"]) != 2500 || num(updated["years"]) != 7 {
		t.Fatalf("coach fields not saved: %#v", updated)
	}
	protected := M{"id": "primary-profile", "firstName": "Чужой", "lastName": "Администратор"}
	chatTestCall(t, a, "POST", edit, nil, true, protected, 403)
	if a.userByID("primary-profile")["firstName"] != "Главный" {
		t.Fatal("main administrator was modified")
	}
}
