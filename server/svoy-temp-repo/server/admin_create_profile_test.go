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

func TestAdminCreatesFirstProfileForExistingAccount(t *testing.T) {
	t.Setenv("SVOY_MODERATION_SECRET", "test-secret-at-least-thirty-two-bytes")
	auth := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		var body M
		if err := json.NewDecoder(r.Body).Decode(&body); err != nil || str(body["action"]) != "lookup" {
			t.Error("unexpected auth request")
			w.WriteHeader(400)
			return
		}
		if str(body["id"]) != "person" {
			w.WriteHeader(404)
			_, _ = w.Write([]byte(`{"error":"Аккаунт не найден"}`))
			return
		}
		_, _ = w.Write([]byte(`{"id":"person","firstName":"Анна","lastName":"Иванова"}`))
	}))
	defer auth.Close()
	upstream, err := url.Parse(auth.URL)
	if err != nil {
		t.Fatal(err)
	}
	a := &App{db: M{"users": []M{}}, admins: map[string]bool{"protected": true},
		stateFile: filepath.Join(t.TempDir(), "state.json"), upstream: upstream, httpClient: auth.Client()}
	call := func(identity, role string, admin bool, code int) string {
		a.mu.Lock()
		defer a.mu.Unlock()
		return chatTestCall(t, a, http.MethodPost, "/api/moderation/profile", nil, admin,
			M{"id": identity, "accountOnly": true, "action": "add", "role": role}, code)
	}
	call("person", "coach", false, 403)
	call("protected", "coach", true, 403)
	call("missing", "coach", true, 404)
	response := call("person", "coach", true, 200)
	var result M
	if json.Unmarshal([]byte(response), &result) != nil || str(result["id"]) == "" {
		t.Fatalf("missing profile id: %s", response)
	}
	profile := a.userByID(str(result["id"]))
	if str(profile["lineId"]) != "person" || str(obj(profile["coach"])["firstName"]) != "Анна" || !incompleteCoach(profile) || published(profile) {
		t.Fatalf("draft profile is incorrect: %#v", profile)
	}
	call("person", "athlete", true, 409)
}

func TestAdminDraftStationAndSubmissionValidation(t *testing.T) {
	t.Setenv("SVOY_REQUIRE_COACH_PHONE", "0")
	coach := M{"id": "coach", "lineId": "person", "role": "coach", "name": "Иван Иванов",
		"coach": M{"firstName": "Иван", "lastName": "Иванов"}, "review": M{"status": "draft", "version": 0}}
	a := &App{db: M{"users": []M{coach}}, stateFile: filepath.Join(t.TempDir(), "state.json"),
		locations: map[string][]float64{"Динамо": {55.79, 37.55}}, metroData: [][]any{{"Динамо", 55.79, 37.55, "Замоскворецкая"}}}
	edit := func(place, line string, radius int, expected int) {
		chatTestCall(t, a, http.MethodPost, "/api/moderation/profile-details", nil, true,
			M{"id": "coach", "firstName": "Иван", "lastName": "Иванов", "place": place, "stationLine": line, "travel": radius}, expected)
	}
	edit("Динамо", "Несуществующая", 2, 400)
	edit("Динамо", "Замоскворецкая", 26, 400)
	edit("Динамо", "Замоскворецкая", 2, 200)
	saved := a.userByID("coach")
	if got := obj(saved["coach"]); got["place"] != "Динамо" || got["stationLine"] != "Замоскворецкая" || num(got["travel"]) != 2 {
		t.Fatalf("station not persisted: %#v", got)
	}
	version := num(reviewOf(saved)["version"])
	submit := func(v float64, expected int) {
		chatTestCall(t, a, http.MethodPost, "/api/moderation/profile", nil, true,
			M{"id": "coach", "action": "submit", "version": v}, expected)
	}
	submit(version+1, 409)
	submit(version, 400)
	saved = a.userByID("coach")
	completeMarketplaceFixture(saved)
	saved["marketplaceSubmitted"] = false
	submit(version, 200)
	saved = a.userByID("coach")
	if reviewOf(saved)["status"] != "pending" || published(saved) {
		t.Fatalf("submitted profile must await approval: %#v", saved)
	}
}

func TestAdminSubmissionStillRequiresConfirmedPhone(t *testing.T) {
	t.Setenv("SVOY_REQUIRE_COACH_PHONE", "1")
	t.Setenv("SVOY_MODERATION_SECRET", "test-secret-at-least-thirty-two-bytes")
	auth := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		_, _ = w.Write([]byte(`{"phone":""}`))
	}))
	defer auth.Close()
	upstream, err := url.Parse(auth.URL)
	if err != nil {
		t.Fatal(err)
	}
	coach := M{"id": "coach", "lineId": "person", "role": "coach", "coach": M{}, "review": M{"status": "draft", "version": 0}}
	completeMarketplaceFixture(coach)
	coach["marketplaceSubmitted"] = false
	a := &App{db: M{"users": []M{coach}}, stateFile: filepath.Join(t.TempDir(), "state.json"), upstream: upstream, httpClient: auth.Client()}
	chatTestCall(t, a, http.MethodPost, "/api/moderation/profile", nil, true,
		M{"id": "coach", "action": "submit", "version": 0}, 403)
	if reviewOf(a.userByID("coach"))["status"] != "draft" {
		t.Fatal("unverified phone submitted")
	}
}

func TestAdminProfileMediaUsesExistingPrivacyAndQualityChecks(t *testing.T) {
	coach := M{"id": "coach", "lineId": "person", "role": "coach", "coach": M{"firstName": "Анна", "lastName": "Иванова"}}
	a := &App{db: M{"users": []M{coach}}, stateFile: filepath.Join(t.TempDir(), "state.json")}
	call := func(kind, data string, version int, admin bool, code int) {
		a.mu.Lock()
		defer a.mu.Unlock()
		chatTestCall(t, a, http.MethodPost, "/api/moderation/profile-media", nil, admin,
			M{"id": "coach", "kind": kind, "version": version, "data": data}, code)
	}
	var raw bytes.Buffer
	if err := jpeg.Encode(&raw, image.NewGray(image.Rect(0, 0, 320, 480)), nil); err != nil {
		t.Fatal(err)
	}
	var tagged bytes.Buffer
	tagged.Write(raw.Bytes()[:2])
	tagged.Write([]byte("\xff\xe1\x00\x10Exif\x00\x00GPS-1234"))
	tagged.Write(raw.Bytes()[2:])
	photo := base64.StdEncoding.EncodeToString(tagged.Bytes())
	call("photo", photo, 0, false, 403)
	call("photo", "not-image", 0, true, 400)
	call("photo", photo, 1, true, 409)
	call("photo", photo, 0, true, 200)
	stored, err := base64.StdEncoding.DecodeString(str(a.userByID("coach")["photo"]))
	if err != nil || bytes.Contains(stored, []byte("GPS-1234")) || !bareJPEG(stored) {
		t.Fatal("photo metadata not stripped")
	}
	call("certificate", photo, 1, true, 400) // a blank image is not a readable certificate
	document := image.NewRGBA(image.Rect(0, 0, 480, 320))
	for y := 0; y < 320; y++ {
		for x := 0; x < 480; x++ {
			col := color.RGBA{R: 250, G: 250, B: 250, A: 255}
			if x > 40 && x < 440 && y > 45 && y < 270 && y%30 < 7 && x%13 < 8 {
				col = color.RGBA{R: 25, G: 25, B: 25, A: 255}
			}
			document.SetRGBA(x, y, col)
		}
	}
	var encoded bytes.Buffer
	if err := jpeg.Encode(&encoded, document, nil); err != nil {
		t.Fatal(err)
	}
	call("certificate", base64.StdEncoding.EncodeToString(encoded.Bytes()), 1, true, 200)
	if len(coachCertificatePhotos(a.userByID("coach"))) != 1 {
		t.Fatal("certificate not saved")
	}
}
