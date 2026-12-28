package main

import (
	"bytes"
	"encoding/base64"
	"encoding/json"
	"image"
	"image/color"
	"image/jpeg"
	"net/http"
	"net/http/httptest"
	"net/url"
	"path/filepath"
	"testing"
)

// Exercise the same operations an administrator uses to create and publish a coach.
func TestAdminCoachCreationThroughPublication(t *testing.T) {
	t.Setenv("SVOY_MODERATION_SECRET", "test-secret-at-least-thirty-two-bytes")
	t.Setenv("SVOY_REQUIRE_COACH_PHONE", "1")
	auth := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		var request M
		if json.NewDecoder(r.Body).Decode(&request) != nil || str(request["id"]) != "person" {
			w.WriteHeader(http.StatusBadRequest)
			return
		}
		switch request["action"] {
		case "lookup":
			_, _ = w.Write([]byte(`{"id":"person","firstName":"Анна","lastName":"Иванова"}`))
		case "verified-phone":
			_, _ = w.Write([]byte(`{"phone":"79990000000"}`))
		default:
			w.WriteHeader(http.StatusBadRequest)
		}
	}))
	defer auth.Close()
	upstream, _ := url.Parse(auth.URL)
	store, err := openProfileStore(filepath.Join(t.TempDir(), "profiles.db"))
	if err != nil {
		t.Fatal(err)
	}
	defer store.close()
	a := &App{db: M{"users": []M{}}, store: store, upstream: upstream, httpClient: auth.Client(),
		admins: map[string]bool{}, sessions: map[string]M{},
		locations: map[string][]float64{"Динамо": {55.79, 37.55}, "Белорусская": {55.78, 37.58}},
		metroData: [][]any{{"Динамо", 55.79, 37.55, "Замоскворецкая"}, {"Белорусская", 55.78, 37.58, "Кольцевая"}}}
	call := func(path string, payload M, status int) string {
		t.Helper()
		a.mu.Lock()
		defer a.mu.Unlock()
		return chatTestCall(t, a, http.MethodPost, path, nil, true, payload, status)
	}
	var created M
	if err := json.Unmarshal([]byte(call("/api/moderation/profile", M{"accountOnly": true, "id": "person", "action": "add", "role": "coach"}, 200)), &created); err != nil {
		t.Fatal(err)
	}
	coachID := str(created["id"])
	if coachID == "" || !integer(a.userByID(coachID)["profileNumber"]) || len(a.catalog()) != 0 {
		t.Fatal("new coach is missing from storage or visible before approval")
	}
	call("/api/moderation/profile", M{"id": coachID, "action": "submit", "version": 0}, 400)
	stops := []any{M{"name": "Динамо", "line": "Замоскворецкая"}, M{"name": "Белорусская", "line": "Кольцевая"}}
	call("/api/moderation/profile-details", M{"id": coachID, "firstName": "Анна", "lastName": "Иванова", "birthYear": 1990,
		"sport": "Бокс", "specialty": "Бокс", "skills": "Техника", "workHistory": "Клуб", "years": 3, "price": 1800,
		"place": "Динамо", "stationLine": "Замоскворецкая", "metroStops": stops, "travel": 2, "certificates": "Сертификат"}, 200)
	if got := rows(obj(a.userByID(coachID)["coach"])["metroStops"]); len(got) != 2 || str(got[1]["name"]) != "Белорусская" {
		t.Fatalf("multiple selected stations were not saved: %#v", got)
	}
	encode := func(img image.Image) string {
		t.Helper()
		var output bytes.Buffer
		if err := jpeg.Encode(&output, img, nil); err != nil {
			t.Fatal(err)
		}
		return base64.StdEncoding.EncodeToString(output.Bytes())
	}
	portrait := encode(image.NewGray(image.Rect(0, 0, 320, 480)))
	version := num(reviewOf(a.userByID(coachID))["version"])
	call("/api/moderation/profile-media", M{"id": coachID, "kind": "photo", "version": version, "data": portrait}, 200)
	document := image.NewRGBA(image.Rect(0, 0, 480, 320))
	for y := 0; y < 320; y++ {
		for x := 0; x < 480; x++ {
			col := color.RGBA{250, 250, 250, 255}
			if x > 40 && x < 440 && y > 45 && y < 270 && y%30 < 7 && x%13 < 8 {
				col = color.RGBA{25, 25, 25, 255}
			}
			document.SetRGBA(x, y, col)
		}
	}
	version = num(reviewOf(a.userByID(coachID))["version"])
	call("/api/moderation/profile-media", M{"id": coachID, "kind": "certificate", "version": version, "data": encode(document)}, 200)
	version = num(reviewOf(a.userByID(coachID))["version"])
	call("/api/moderation/profile", M{"id": coachID, "action": "submit", "version": version}, 200)
	if len(a.catalog()) != 0 || reviewOf(a.userByID(coachID))["status"] != "pending" {
		t.Fatal("submitted coach should be pending and hidden")
	}
	publicCatalog := func() []M {
		t.Helper()
		response := httptest.NewRecorder()
		a.ServeHTTP(response, httptest.NewRequest(http.MethodGet, "http://localhost/api/state", nil))
		var state M
		if response.Code != http.StatusOK || json.Unmarshal(response.Body.Bytes(), &state) != nil {
			t.Fatalf("public state unavailable: %d %s", response.Code, response.Body.String())
		}
		return rows(state["coaches"])
	}
	if len(publicCatalog()) != 0 {
		t.Fatal("pending coach appeared in public API")
	}
	version = num(reviewOf(a.userByID(coachID))["version"])
	review := M{"id": coachID, "decision": "approved", "version": version}
	call("/api/moderation/review", review, 400)
	review["documentsChecked"] = true
	call("/api/moderation/review", review, 200)
	catalog := a.catalog()
	if len(catalog) != 1 || str(catalog[0]["id"]) != coachID || len(rows(catalog[0]["metroStops"])) != 2 {
		t.Fatalf("approved profile missing or incomplete in shared catalog: %#v", catalog)
	}
	if state := publicCatalog(); len(state) != 1 || str(state[0]["id"]) != coachID {
		t.Fatalf("approved profile missing from public API used by clients: %#v", state)
	}
}
