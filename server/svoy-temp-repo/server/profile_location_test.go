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
	"path/filepath"
	"strings"
	"testing"
	"time"
)

func TestCoachLocationAndCertificatesPersistAndRespectPublication(t *testing.T) {
	t.Setenv("GOOGLE_MAPS_EMBED_KEY", "fixture-key")
	path := filepath.Join(t.TempDir(), "profiles.db")
	store, err := openProfileStore(path)
	if err != nil {
		t.Fatal(err)
	}
	defer func() { store.close() }()
	makePhoto := func(red uint8) []byte {
		img := image.NewRGBA(image.Rect(0, 0, 12, 12))
		img.SetRGBA(0, 0, color.RGBA{R: red, A: 255})
		var output bytes.Buffer
		if err := jpeg.Encode(&output, img, nil); err != nil {
			t.Fatal(err)
		}
		return output.Bytes()
	}
	first := makePhoto(250)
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
	var encodedDocument bytes.Buffer
	if err := jpeg.Encode(&encodedDocument, document, nil); err != nil {
		t.Fatal(err)
	}
	second := encodedDocument.Bytes()
	for y := 0; y < 320; y++ {
		for x := 0; x < 480; x++ {
			document.SetRGBA(x, y, color.RGBA{R: 250, G: 250, B: 250, A: 255})
		}
	}
	encodedDocument = bytes.Buffer{}
	if err := jpeg.Encode(&encodedDocument, document, nil); err != nil {
		t.Fatal(err)
	}
	blankDocument := base64.StdEncoding.EncodeToString(encodedDocument.Bytes())

	user := M{"id": "test-coach", "role": "coach", "lineId": "identity", "name": "Иванов Иван",
		"photo": base64.StdEncoding.EncodeToString(first), "certificate": base64.StdEncoding.EncodeToString(first),
		"coach": M{"name": "Иванов Иван", "sport": "Бокс", "place": "Динамо", "point": []float64{55.789, 37.558}}}
	a := &App{db: M{"users": []M{user}}, store: store, locations: map[string][]float64{"Динамо": {55.789, 37.558}},
		admins: map[string]bool{"admin-test": true},
		sessions: map[string]M{"admin-session": {"role": "athlete", "lineId": "admin-test", "adminEmailUntil": float64(time.Now().Add(time.Minute).UnixMilli()),
			"expires": float64(time.Now().Add(time.Hour).UnixMilli())}, "coach-session": {"role": "coach", "userId": "test-coach", "lineId": "identity",
			"expires": float64(time.Now().Add(time.Hour).UnixMilli())}}}
	call := func(method, host, path string, payload M, owner bool) *httptest.ResponseRecorder {
		t.Helper()
		var body []byte
		if payload != nil {
			body, err = json.Marshal(payload)
			if err != nil {
				t.Fatal(err)
			}
		}
		req := httptest.NewRequest(method, "https://"+host+path, bytes.NewReader(body))
		req.Header.Set("Origin", "https://"+host)
		if host == "admin.svtp.duckdns.org" {
			req.AddCookie(&http.Cookie{Name: "aspart", Value: "admin-session"})
		}
		if owner {
			req.AddCookie(&http.Cookie{Name: "aspart_coach", Value: "coach-session"})
		}
		response := httptest.NewRecorder()
		a.ServeHTTP(response, req)
		return response
	}
	if w := call("POST", "coach.svtp.duckdns.org", "/api/coach-certificate/check", M{"photo": blankDocument}, true); w.Code != 400 {
		t.Fatalf("blank certificate accepted: %d %s", w.Code, w.Body)
	}
	if w := call("POST", "coach.svtp.duckdns.org", "/api/coach-certificate/check",
		M{"photo": base64.StdEncoding.EncodeToString(second)}, true); w.Code != 200 {
		t.Fatalf("document with text-like content rejected: %d %s", w.Code, w.Body)
	}
	edit := M{"birthYear": 1990, "certificates": "Тренер по боксу", "firstName": "Иван", "lastName": "Иванов", "patronymic": "-", "sport": "Бокс", "place": "Динамо",
		"specialty": "Бокс", "skills": "Техника", "workHistory": "Клуб", "price": 1800, "travel": 0, "years": 3,
		"trainingPoint":     []float64{55.781, 37.552},
		"certificatePhotos": []string{base64.StdEncoding.EncodeToString(first), base64.StdEncoding.EncodeToString(second)}}
	if w := call("POST", "coach.svtp.duckdns.org", "/api/coach", edit, true); w.Code != 200 {
		t.Fatalf("save failed: %d %s", w.Code, w.Body)
	}
	if w := call("GET", "svtp.duckdns.org", "/certificate/test-coach/1", nil, false); w.Code != 404 {
		t.Fatalf("unpublished certificate visible to visitor: %d", w.Code)
	}
	if w := call("GET", "coach.svtp.duckdns.org", "/certificate/test-coach/1", nil, true); w.Code != 200 || !bytes.Equal(w.Body.Bytes(), second) {
		t.Fatalf("owner cannot see second certificate: %d", w.Code)
	}
	store.close()
	store, err = openProfileStore(path)
	if err != nil {
		t.Fatal(err)
	}
	a.store = store
	a.db, err = store.load("")
	if err != nil {
		t.Fatal(err)
	}
	if state := call("GET", "svtp.duckdns.org", "/api/state", nil, false).Body.String(); strings.Contains(state, "test-coach") {
		t.Fatal("pending coach visible to athletes")
	}
	review := M{"id": "test-coach", "decision": "approved", "version": reviewOf(a.userByID("test-coach"))["version"]}
	if w := call("POST", "admin.svtp.duckdns.org", "/api/moderation/review", review, false); w.Code != 400 {
		t.Fatalf("approval without document check: %d %s", w.Code, w.Body)
	}
	review["documentsChecked"] = true
	if w := call("POST", "admin.svtp.duckdns.org", "/api/moderation/review", review, false); w.Code != 200 {
		t.Fatalf("approval failed: %d %s", w.Code, w.Body)
	}
	card := call("GET", "svtp.duckdns.org", "/api/state", nil, false).Body.String()
	for _, want := range []string{`"trainingPoint":[55.781,37.552]`, `"certificatePhotoCount":2`, `"googleMapsEmbedKey":"fixture-key"`} {
		if !strings.Contains(card, want) {
			t.Fatalf("catalog lacks %s: %s", want, card)
		}
	}
	if strings.Contains(card, base64.StdEncoding.EncodeToString(first)) {
		t.Fatal("document bytes must not be in catalog JSON")
	}
	if w := call("GET", "svtp.duckdns.org", "/certificate/test-coach/1", nil, false); w.Code != 200 || !bytes.Equal(w.Body.Bytes(), second) {
		t.Fatalf("published certificate unavailable to visitor: %d", w.Code)
	}
	if w := call("GET", "svtp.duckdns.org", "/certificate/test-coach", nil, false); w.Code != 200 || !bytes.Equal(w.Body.Bytes(), first) {
		t.Fatalf("legacy certificate route unavailable: %d", w.Code)
	}
	basic := M{"basicProfile": true, "birthYear": 1990, "firstName": "Иван", "lastName": "Иванов", "patronymic": "-", "sport": "Бокс", "place": "Динамо"}
	for _, status := range []string{"approved", "pending"} {
		if status == "pending" {
			basic["sport"] = "Теннис"
		}
		w := call("POST", "coach.svtp.duckdns.org", "/api/coach", basic, true)
		if w.Code != 200 || reviewOf(a.userByID("test-coach"))["status"] != status {
			t.Fatalf("expected %s after basic save: %d %.150s", status, w.Code, w.Body.String())
		}
		if doc := call("GET", "coach.svtp.duckdns.org", "/certificate/test-coach/1", nil, true); !bytes.Equal(doc.Body.Bytes(), second) {
			t.Fatal("lost proof")
		}
	}
}
