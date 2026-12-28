package main

import (
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"net/url"
	"path/filepath"
	"testing"
)

func TestAdminManageAccountWithoutProfile(t *testing.T) {
	t.Setenv("SVOY_MODERATION_SECRET", "test-only-secret-at-least-32-characters")
	var requests []M
	auth := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		var input M
		if r.URL.Path != "/internal/moderation/account" || json.NewDecoder(r.Body).Decode(&input) != nil {
			t.Error("unexpected upstream request")
			w.WriteHeader(400)
			return
		}
		requests = append(requests, input)
		w.Write([]byte(`{"ok":true}`))
	}))
	defer auth.Close()
	upstream, err := url.Parse(auth.URL)
	if err != nil {
		t.Fatal(err)
	}
	a := &App{db: M{"users": []M{{"id": "p", "lineId": "has-profile"}}},
		admins: map[string]bool{"protected": true}, sessions: map[string]M{"target": {"lineId": "no-profile"}},
		stateFile: filepath.Join(t.TempDir(), "state.json"), upstream: upstream, httpClient: auth.Client()}
	call := func(id, action, confirm string, admin bool, code int) {
		chatTestCall(t, a, "POST", "/api/moderation/manage-account", nil, admin,
			M{"id": id, "accountOnly": true, "action": action, "confirm": confirm, "email": "verified@example.test"}, code)
	}
	call("no-profile", "email", "", false, 403)
	call("protected", "email", "", true, 403)
	call("has-profile", "delete", "УДАЛИТЬ", true, 409)
	call("no-profile", "delete", "", true, 400)
	if len(requests) != 0 {
		t.Fatal("invalid request reached the auth service")
	}
	call("no-profile", "email", "", true, 200)
	call("no-profile", "delete", "УДАЛИТЬ", true, 200)
	if len(requests) != 2 || requests[0]["email"] != "verified@example.test" || requests[1]["requireExisting"] != true {
		t.Fatalf("incorrect upstream request: %#v", requests)
	}
	if !truth(obj(a.db["deletedAccounts"])["no-profile"]) || a.sessions["target"] != nil {
		t.Fatal("account deletion was not reflected in site state")
	}
}
