package main

import (
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"path/filepath"
	"strings"
	"testing"
	"time"
)

func TestPrivateAndroidHistory(t *testing.T) {
	t.Setenv("ADMIN_APP_URL", "https://admin.example")
	user := M{"id": "u", "lineId": "l", "role": "athlete"}
	app := &App{db: M{"users": []M{user}}, sessions: map[string]M{}, admins: map[string]bool{"mod": true}, stateFile: filepath.Join(t.TempDir(), "state.json")}
	for token, identity := range map[string]string{"normal": "l", "mod": "mod", "other": "other"} {
		app.sessions[token] = M{"lineId": identity, "role": "athlete", "expires": nowMS() + 360000, "adminEmailUntil": nowMS() + 360000}
	}
	app.sessions["normal"]["userId"] = "u"
	phone := strings.Repeat("12", 32)
	ask := func(want int, token, path, device string, body M) M {
		t.Helper()
		origin := "https://svtp.duckdns.org"
		if token == "mod" {
			origin = "https://admin.example"
		}
		method := "GET"
		if body != nil {
			method = "POST"
		}
		value, _ := json.Marshal(body)
		r := httptest.NewRequest(method, origin+path, strings.NewReader(string(value)))
		r.Header.Set("Origin", origin)
		r.Header.Set("X-Svoy-Device", device)
		r.Header.Set("X-Forwarded-For", "203.0.113.57")
		r.AddCookie(&http.Cookie{Name: "aspart", Value: token})
		w := httptest.NewRecorder()
		app.ServeHTTP(w, r)
		if w.Code != want {
			t.Fatalf("%v %v %v %v", path, w.Code, want, w.Body.String())
		}
		data := M{}
		json.Unmarshal(w.Body.Bytes(), &data)
		return data
	}
	accept := M{"version": privacyVersion, "accept": true}
	ask(403, "normal", "/api/privacy/place", phone, M{"consent": true})
	ask(400, "normal", "/api/privacy", phone, M{})
	ask(200, "normal", "/api/privacy", phone, accept)
	ask(400, "normal", "/api/privacy/place", phone, M{"lat": 55.7585, "lon": 37.64657})
	for range 6 {
		ask(200, "normal", "/api/privacy/place", phone, M{"lat": 55.7585, "lon": 37.64657, "consent": true})
	}
	places := rows(ask(200, "normal", "/api/privacy/places", phone, nil)["places"])
	if len(places) != 5 || places[0]["lon"] != 37.647 {
		t.Fatal(places)
	}
	ask(403, "other", "/api/privacy/places", phone, nil)
	ask(403, "normal", "/api/moderation?view=user&id=u", phone, nil)
	admin := obj(ask(200, "mod", "/api/moderation?view=user&id=u", "", nil)["privacy"])
	record := rows(admin["devices"])[0]
	if record["key"] != nil || len(rows(admin["places"])) != 5 || rows(admin["addresses"])[0]["ip"] == "203.0.113.57" {
		t.Fatal(admin)
	}
	ask(200, "normal", "/api/privacy/place", phone, M{"clear": true})
	if len(rows(app.privacyDetails("l")["places"])) != 0 {
		t.Fatal("not cleared")
	}
	ban := M{"userId": "u", "id": record["id"], "ban": true, "reason": "test ban"}
	ask(403, "normal", "/api/moderation/device", phone, ban)
	ask(200, "mod", "/api/moderation/device", "", ban)
	ask(403, "other", "/api/privacy", phone, accept)
	ask(403, "normal", "/api/state", "", nil)
	ban["ban"] = false
	ask(200, "mod", "/api/moderation/device", "", ban)
	ask(200, "normal", "/api/privacy", phone, accept)
	if len(recent([]M{{"at": time.Now().Add(-historyWindow - time.Minute).UnixMilli()}}, 5)) > 0 {
		t.Fatal("expired")
	}
}

func TestDeviceBanProtectsAdministratorsAndSharedDevices(t *testing.T) {
	t.Setenv("ADMIN_APP_URL", "https://admin.example")
	sharedKey, regularKey := strings.Repeat("a", 64), strings.Repeat("b", 64)
	app := &App{
		db: M{
			"users": []M{
				{"id": "owner-profile", "lineId": "owner", "role": "athlete"},
				{"id": "regular-profile", "lineId": "regular", "role": "athlete"},
			},
			"privacy": M{
				"owner":   M{"devices": []M{{"id": "owner-device", "key": sharedKey}}},
				"regular": M{"devices": []M{{"id": "shared-device", "key": sharedKey}, {"id": "regular-device", "key": regularKey}}},
			},
		},
		admins:    map[string]bool{"moderator": true, "owner-profile": true},
		sessions:  map[string]M{"moderator-session": {"lineId": "moderator", "role": "athlete", "expires": nowMS() + 360000, "adminEmailUntil": nowMS() + 360000}},
		stateFile: filepath.Join(t.TempDir(), "state.json"),
	}
	ask := func(user, device string, ban bool, want int) {
		t.Helper()
		body, _ := json.Marshal(M{"userId": user, "id": device, "ban": ban, "reason": "Тест защиты"})
		r := httptest.NewRequest("POST", "https://admin.example/api/moderation/device", strings.NewReader(string(body)))
		r.Header.Set("Origin", "https://admin.example")
		r.AddCookie(&http.Cookie{Name: "aspart", Value: "moderator-session"})
		w := httptest.NewRecorder()
		app.ServeHTTP(w, r)
		if w.Code != want {
			t.Fatalf("device %s, ban %v: got %d, want %d: %s", device, ban, w.Code, want, w.Body.String())
		}
	}
	ask("owner-profile", "owner-device", true, http.StatusForbidden)
	ask("regular-profile", "shared-device", true, http.StatusForbidden)
	if len(obj(app.db["deviceBans"])) != 0 {
		t.Fatal("protected device was blocked")
	}
	ask("regular-profile", "regular-device", true, http.StatusOK)
	ask("regular-profile", "regular-device", false, http.StatusOK)
}
