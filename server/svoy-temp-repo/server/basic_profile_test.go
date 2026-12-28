package main

import (
	"bytes"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"path/filepath"
	"testing"
	"time"
)

func TestBasicProfiles(t *testing.T) {
	for _, role := range []string{"athlete", "coach"} {
		t.Run(role, func(t *testing.T) {
			store, err := openProfileStore(filepath.Join(t.TempDir(), "basic.db"))
			if err != nil {
				t.Fatal(err)
			}
			defer store.close()
			user := M{"id": "test", "lineId": "identity", "role": role, "needsAthleteProfile": role == "athlete"}
			a := &App{db: M{"users": []M{user}}, store: store, locations: map[string][]float64{"Динамо": {55.79, 37.55}}, metros: map[string]bool{"Динамо": true}, sessions: map[string]M{"session": {"role": role, "userId": "test", "lineId": "identity", "expires": float64(time.Now().Add(time.Hour).UnixMilli())}}}
			host, cookie := "svtp.duckdns.org", "aspart"
			if role == "coach" {
				host = "coach." + host
				cookie = "aspart_coach"
			}
			data := M{"basicProfile": true, "firstName": "Иван", "lastName": "Иванов", "patronymic": "-", "birthYear": 1990, "preferredMetro": "Динамо", "place": "Динамо", "sport": "Бокс"}
			post := func(want int) {
				body, _ := json.Marshal(data)
				req := httptest.NewRequest("POST", "https://"+host+"/api/"+role, bytes.NewReader(body))
				req.Header.Set("Origin", "https://"+host)
				req.AddCookie(&http.Cookie{Name: cookie, Value: "session"})
				w := httptest.NewRecorder()
				a.ServeHTTP(w, req)
				if w.Code != want {
					t.Fatalf("%d %s", w.Code, w.Body)
				}
			}
			post(200)
			got := a.userByID("test")
			if num(got["birthYear"]) != 1990 || incompleteCoach(got) || truth(got["needsAthleteProfile"]) {
				t.Fatal("incomplete")
			}
			if role == "coach" {
				if reviewOf(got)["status"] != "draft" {
					t.Fatal("basic profile submitted for review")
				}
				c := coachCard(got)
				if truth(c["birthYear"]) || !truth(c["negotiable"]) || published(got) {
					t.Fatal("coach defaults")
				}
				data["price"] = 1700
				data["skills"] = "Техника"
				data["workHistory"] = "Клуб"
				post(200)
				delete(data, "price")
				delete(data, "skills")
				delete(data, "workHistory")
				post(200)
				c = coachCard(a.userByID("test"))
				if num(c["price"]) != 1700 || c["skills"] != "Техника" || c["workHistory"] != "Клуб" {
					t.Fatal("lost optional details")
				}
			} else {
				data["birthDate"] = "1990-04-04"
				post(200)
				delete(data, "birthDate")
				post(200)
				if a.userByID("test")["birthDate"] != "1990-04-04" {
					t.Fatal("lost date")
				}
			}
			data["birthYear"] = 3000
			post(400)
		})
	}
}
