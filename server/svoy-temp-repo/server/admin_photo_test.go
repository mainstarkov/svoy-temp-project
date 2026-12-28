package main

import (
	"bytes"
	"encoding/base64"
	"encoding/json"
	"image"
	"image/jpeg"
	"net/http"
	"net/http/httptest"
	"path/filepath"
	"testing"
	"time"
)

func TestAdminUsersExposeAndServePrivatePhotos(t *testing.T) {
	t.Setenv("ADMIN_APP_URL", "")
	t.Setenv("NODE_ENV", "production")
	var imageBytes bytes.Buffer
	if err := jpeg.Encode(&imageBytes, image.NewRGBA(image.Rect(0, 0, 8, 8)), nil); err != nil {
		t.Fatal(err)
	}
	photo := base64.StdEncoding.EncodeToString(imageBytes.Bytes())
	a := &App{
		db: M{"users": []M{
			{"id": "athlete-1", "lineId": "athlete-owner", "role": "athlete", "profileNumber": 10, "name": "Спортсмен", "photo": photo},
			{"id": "coach-1", "lineId": "coach-owner", "role": "coach", "profileNumber": 11, "name": "Тренер", "photo": photo, "coach": M{"sport": "Бокс"}, "review": M{"status": "pending"}},
			{"id": "athlete-2", "lineId": "other", "role": "athlete", "profileNumber": 12, "name": "Нет фото"},
		}},
		admins: map[string]bool{"admin-id": true},
		sessions: map[string]M{
			"admin-session": {"role": "athlete", "lineId": "admin-id", "adminEmailUntil": float64(time.Now().Add(time.Minute).UnixMilli()), "expires": float64(time.Now().Add(time.Hour).UnixMilli())},
			"expired-admin": {"role": "athlete", "lineId": "admin-id", "adminEmailUntil": float64(time.Now().Add(-time.Minute).UnixMilli()), "expires": float64(time.Now().Add(time.Hour).UnixMilli())},
		},
	}
	// Exercise the same persisted profile representation used in production.
	store, err := openProfileStore(filepath.Join(t.TempDir(), "profiles.db"))
	if err != nil {
		t.Fatal(err)
	}
	defer store.close()
	if err := store.save(a.db); err != nil {
		t.Fatal(err)
	}
	a.db, err = store.load("")
	if err != nil {
		t.Fatal(err)
	}
	request := func(host, path, session string) *httptest.ResponseRecorder {
		t.Helper()
		r := httptest.NewRequest(http.MethodGet, "https://"+host+path, nil)
		if session != "" {
			r.AddCookie(&http.Cookie{Name: "aspart", Value: session})
		}
		w := httptest.NewRecorder()
		a.ServeHTTP(w, r)
		return w
	}
	if w := request("admin.svtp.duckdns.org", "/api/moderation?view=users", ""); w.Code != http.StatusForbidden {
		t.Fatalf("anonymous listing: %d", w.Code)
	}
	w := request("admin.svtp.duckdns.org", "/api/moderation?view=users", "admin-session")
	var listing struct {
		Users []struct {
			ID       string `json:"id"`
			HasPhoto bool   `json:"hasPhoto"`
		} `json:"users"`
	}
	if w.Code != http.StatusOK || json.Unmarshal(w.Body.Bytes(), &listing) != nil {
		t.Fatalf("admin listing: %d %s", w.Code, w.Body.String())
	}
	if bytes.Contains(w.Body.Bytes(), []byte(photo)) {
		t.Fatal("photo bytes leaked in listing")
	}
	wants := map[string]bool{"athlete-1": true, "coach-1": true, "athlete-2": false}
	for _, u := range listing.Users {
		if expected, ok := wants[u.ID]; !ok || u.HasPhoto != expected {
			t.Fatalf("wrong photo flag: %+v", u)
		}
		delete(wants, u.ID)
	}
	if len(wants) != 0 {
		t.Fatalf("missing users: %v", wants)
	}
	for _, id := range []string{"athlete-1", "coach-1"} {
		w = request("admin.svtp.duckdns.org", "/photo/"+id, "admin-session")
		if w.Code != http.StatusOK || w.Header().Get("Content-Type") != "image/jpeg" || w.Header().Get("Cache-Control") != "private, no-store" || !bytes.Equal(w.Body.Bytes(), imageBytes.Bytes()) {
			t.Fatalf("admin photo %s: %d %s", id, w.Code, w.Body.String())
		}
		for _, check := range []struct{ host, session string }{{"admin.svtp.duckdns.org", ""}, {"admin.svtp.duckdns.org", "expired-admin"}, {"svtp.duckdns.org", "admin-session"}} {
			if denied := request(check.host, "/photo/"+id, check.session); denied.Code != http.StatusNotFound {
				t.Fatalf("private photo %s leaked on %s with session %q: %d", id, check.host, check.session, denied.Code)
			}
		}
	}
}
