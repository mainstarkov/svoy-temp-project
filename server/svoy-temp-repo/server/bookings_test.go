package main

import (
	"net/http"
	"net/http/httptest"
	"net/url"
	"os"
	"path/filepath"
	"reflect"
	"strings"
	"testing"
	"time"
)

func expectBookingError(t *testing.T, status int, action func()) {
	t.Helper()
	defer func() {
		value := recover()
		err, ok := value.(apiError)
		if !ok || err.status != status {
			t.Errorf("error = %#v; want HTTP %d", value, status)
		}
	}()
	action()
}

func TestCanonicalAccountChecksProfileBeforeCreatingOne(t *testing.T) {
	identity := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, _ *http.Request) {
		w.Header().Set("Content-Type", "application/json")
		_, _ = w.Write([]byte(`{"account":{"id":"linked-identity","firstName":"Мария","lastName":"Смирнова"}}`))
	}))
	defer identity.Close()
	upstream, err := url.Parse(identity.URL)
	if err != nil {
		t.Fatal(err)
	}
	a := &App{db: M{"users": []M{{"id": "athlete-profile", "lineId": "linked-identity", "role": "athlete", "name": "Мария Смирнова"}}, "bookings": []M{}},
		stateFile: filepath.Join(t.TempDir(), "db.json"), sessions: map[string]M{}, upstream: upstream, httpClient: identity.Client()}
	call := func(role, method, body string) *httptest.ResponseRecorder {
		r := httptest.NewRequest(method, "/auth/profiles", strings.NewReader(body))
		r.AddCookie(&http.Cookie{Name: "line_session", Value: "existing-login"})
		r.Header.Set("Origin", "http://example.test")
		r.Host = "example.test"
		if role == "coach" {
			r.Header.Set("X-Svoy-App", "coach")
		}
		if method == http.MethodPost {
			r.Header.Set("Content-Type", "application/json")
		}
		out := httptest.NewRecorder()
		a.ServeHTTP(out, r)
		return out
	}
	athlete := call("athlete", http.MethodGet, "")
	if athlete.Code != http.StatusOK || !strings.Contains(athlete.Body.String(), `"activeRole":"athlete"`) {
		t.Fatalf("existing athlete profile was not detected: %d %s", athlete.Code, athlete.Body.String())
	}
	returning := call("athlete", http.MethodPost, `{"role":"athlete"}`)
	if returning.Code != http.StatusOK || !strings.Contains(returning.Body.String(), `"next":"/account#home"`) || len(rows(a.db["users"])) != 1 {
		t.Fatalf("returning athlete should land on home: %d %s", returning.Code, returning.Body.String())
	}
	coachCheck := call("coach", http.MethodGet, "")
	if coachCheck.Code != http.StatusOK || !strings.Contains(coachCheck.Body.String(), `"activeRole":null`) {
		t.Fatalf("missing coach profile was not detected: %d %s", coachCheck.Code, coachCheck.Body.String())
	}
	first := call("coach", http.MethodPost, `{"role":"coach"}`)
	if first.Code != http.StatusOK {
		t.Fatalf("coach profile creation failed: %d %s", first.Code, first.Body.String())
	}
	createdID := rows(a.db["users"])[1]["id"]
	second := call("coach", http.MethodPost, `{"role":"coach"}`)
	if second.Code != http.StatusOK || len(rows(a.db["users"])) != 2 || rows(a.db["users"])[1]["id"] != createdID {
		t.Fatalf("existing coach profile was duplicated: %d users=%d", second.Code, len(rows(a.db["users"])))
	}
}

func TestOneCanonicalAccountRouteForAthleteAndCoach(t *testing.T) {
	if workspace(false) != "/account" || workspace(true) != workspace(false) {
		t.Fatalf("roles do not share one account route: athlete=%q coach=%q", workspace(false), workspace(true))
	}
	dir := t.TempDir()
	if err := os.WriteFile(filepath.Join(dir, "index.html"), []byte("<html><body></body></html>"), 0600); err != nil {
		t.Fatal(err)
	}
	for _, app := range []struct {
		name  string
		coach bool
	}{{"athlete", false}, {"coach", true}} {
		t.Run(app.name, func(t *testing.T) {
			for _, suffix := range []string{"", "?settings=signin", "?settings=login"} {
				r := httptest.NewRequest(http.MethodGet, "/account"+suffix, nil)
				if app.coach {
					r.Header.Set("X-Svoy-App", "coach")
				}
				response := httptest.NewRecorder()
				(&App{siteDir: dir}).ServeHTTP(response, r)
				if response.Code != http.StatusOK || !strings.Contains(response.Body.String(), `data-workspace="account"`) {
					t.Fatalf("canonical account route did not render: %d %s", response.Code, response.Body.String())
				}
			}
		})
	}
}

func TestAccountAuthFlowLoadsRegistrationPageInsideCanonicalAccountURL(t *testing.T) {
	upstream := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Path != "/" || r.URL.Query().Get("aspart") != "01234567-89ab-cdef-0123-456789abcdef" {
			t.Errorf("unexpected auth page target: path=%q query=%q", r.URL.Path, r.URL.RawQuery)
		}
		if r.Header.Get("X-Aspart-House") != "coach" {
			t.Errorf("coach application context was not forwarded")
		}
		w.Header().Set("Content-Type", "text/html; charset=utf-8")
		_, _ = w.Write([]byte(`<html><body class="auth"><div id="root">AUTH_FORM</div></body></html>`))
	}))
	defer upstream.Close()
	upstreamURL, err := url.Parse(upstream.URL)
	if err != nil {
		t.Fatal(err)
	}
	dir := t.TempDir()
	if err = os.WriteFile(filepath.Join(dir, "index.html"), []byte(`<html><body>LOCAL_ACCOUNT_SHELL</body></html>`), 0600); err != nil {
		t.Fatal(err)
	}
	if err = os.WriteFile(filepath.Join(dir, "athlete-auth.html"), []byte(`<body class="auth-page">AUTH_FORM</body>`), 0600); err != nil {
		t.Fatal(err)
	}
	a := &App{siteDir: dir, upstream: upstreamURL, httpClient: upstream.Client()}
	// Browsers do not send the fragment to the server.
	r := httptest.NewRequest(http.MethodGet, "/account?aspart=01234567-89ab-cdef-0123-456789abcdef", nil)
	r.Header.Set("X-Svoy-App", "coach")
	response := httptest.NewRecorder()
	a.ServeHTTP(response, r)
	if response.Code != 200 || !strings.Contains(response.Body.String(), "AUTH_FORM") || !strings.Contains(response.Body.String(), `data-app="coach"`) || strings.Contains(response.Body.String(), "LOCAL_ACCOUNT_SHELL") {
		t.Fatalf("registration flow did not render on canonical account URL: %d %s", response.Code, response.Body.String())
	}
}

func TestBookingTermsAndExpiry(t *testing.T) {
	now := time.Date(2026, 12, 3, 10, 0, 0, 0, time.UTC)
	when, price := bookingTerms("2026-12-03T14:30+03:00", float64(0), now)
	if when != "2026-12-03T11:30:00.000Z" || price != 0 {
		t.Fatalf("terms = %s / %d", when, price)
	}
	for _, amount := range []any{nil, "10", -1, 0.25, 100001} {
		expectBookingError(t, http.StatusBadRequest, func() {
			bookingTerms("2026-12-03T14:30+03:00", amount, now)
		})
	}
	expired := M{"status": "pending", "time": now.Format(time.RFC3339)}
	if bookingStatus(expired, now) != "expired" || expired["status"] != "pending" {
		t.Fatal("expiry projection should not mutate stored booking")
	}
}

func TestBookingResolutionPreservesParticipantsAndCancelsOtherOffers(t *testing.T) {
	future := time.Now().Add(24 * time.Hour).UTC().Format(time.RFC3339Nano)
	request := M{"id": "request-1", "athleteId": "athlete", "lineId": "private", "status": "open"}
	chosen := M{"id": "chosen", "requestId": "request-1", "athleteId": "athlete", "coachId": "coach-1",
		"time": future, "status": "pending", "version": 1, "agreed": []any{"coach-1"}}
	other := M{"id": "other", "requestId": "request-1", "athleteId": "athlete", "coachId": "coach-2",
		"time": future, "status": "pending", "version": 1, "agreed": []any{"coach-2"}}
	unrelated := M{"id": "unrelated", "athleteId": "stranger", "coachId": "coach-1", "time": future, "status": "pending", "version": 1}
	a := App{db: M{"bookings": []M{chosen, other, unrelated}, "trainingRequests": []M{request}},
		stateFile: filepath.Join(t.TempDir(), "data.json")}
	athlete := M{"id": "athlete", "role": "athlete"}
	stranger := M{"id": "stranger", "role": "athlete"}
	if got := a.listBookings(athlete); len(got) != 2 || got[0]["id"] != "other" {
		t.Fatalf("unexpected booking projection: %#v", got)
	}
	if got := a.visibleRequests(athlete); len(got) != 1 || got[0]["lineId"] != nil {
		t.Fatalf("unexpected request projection: %#v", got)
	}

	input := M{"id": "chosen", "action": "accept", "version": 1}
	expectBookingError(t, http.StatusNotFound, func() { a.respondBooking(stranger, input, nil) })
	expectBookingError(t, http.StatusConflict, func() {
		a.respondBooking(athlete, M{"id": "chosen", "action": "accept", "version": "1"}, nil)
	})
	a.respondBooking(athlete, input, nil)
	records := rows(a.db["bookings"])
	if records[0]["status"] != "confirmed" || records[1]["status"] != "cancelled" ||
		records[2]["status"] != "pending" || rows(a.db["trainingRequests"])[0]["status"] != "matched" {
		t.Fatalf("unexpected resolved state: %#v", a.db)
	}
	if chosen["status"] != "pending" || other["status"] != "pending" || request["status"] != "open" {
		t.Fatal("updates should not mutate the previous snapshot")
	}
	expectBookingError(t, http.StatusConflict, func() { a.respondBooking(athlete, input, nil) })
}

func TestBookingOverlapRejectsConflictingConfirmations(t *testing.T) {
	when := time.Now().Add(24 * time.Hour).UTC()
	confirmed := M{"id": "first", "athleteId": "other", "coachId": "coach", "time": when.Format(time.RFC3339), "status": "confirmed"}
	pending := M{"id": "second", "athleteId": "athlete", "coachId": "coach", "time": when.Add(59 * time.Minute).Format(time.RFC3339),
		"status": "pending", "version": 2, "agreed": []string{"coach"}}
	a := App{db: M{"bookings": []M{confirmed, pending}}, stateFile: filepath.Join(t.TempDir(), "data.json")}
	expectBookingError(t, http.StatusConflict, func() {
		a.respondBooking(M{"id": "athlete", "role": "athlete"}, M{"id": "second", "action": "accept", "version": 2}, nil)
	})
}

func TestDirectBookingCreatesOneMessageAndPreservesStoredAgreement(t *testing.T) {
	athlete := M{"id": "athlete", "role": "athlete", "lineId": "athlete-auth", "name": "Спортсмен"}
	coach := M{"id": "coach", "role": "coach", "lineId": "coach-auth", "coach": M{"id": "coach", "price": 1200},
		"review": M{"status": "approved"}}
	completeMarketplaceFixture(coach)
	a := App{db: M{"users": []M{athlete, coach}, "bookings": []M{}},
		stateFile: filepath.Join(t.TempDir(), "data.json")}
	input := M{"coachId": "coach", "total": 2400, "time": nextSlot()}
	first, status := a.createBooking(athlete, input)
	if status != http.StatusCreated || first["chatPeerId"] != "coach" {
		t.Fatalf("first booking = %#v / %d", first, status)
	}
	second, status := a.createBooking(athlete, input)
	messages := rows(a.chatWith(athlete, coach)["messages"])
	if status != http.StatusOK || second["id"] != first["id"] || len(rows(a.db["bookings"])) != 1 || len(messages) != 1 {
		t.Fatalf("retry should not duplicate booking or message: %#v / %#v", second, messages)
	}
	if messages[0]["id"] != first["id"] || obj(messages[0]["training"])["price"] != 2400 ||
		rows(a.db["bookings"])[0]["chatPeerId"] != nil {
		t.Fatalf("unexpected chat or booking serialization: %#v", a.db)
	}
}

func TestCoachAcceptsDirectTrainingProposal(t *testing.T) {
	athlete := M{"id": "athlete", "role": "athlete", "lineId": "athlete-auth", "name": "Спортсмен"}
	coach := M{"id": "coach", "role": "coach", "lineId": "coach-auth", "photo": "photo",
		"coach": M{"id": "coach", "price": 1200, "firstName": "Иван", "lastName": "Иванов",
			"sport": "Бокс", "specialty": "Бокс", "skills": "ОФП", "workHistory": "Клуб", "years": 3},
		"review": M{"status": "approved"}}
	completeMarketplaceFixture(coach)
	a := App{db: M{"users": []M{athlete, coach}, "bookings": []M{}},
		stateFile: filepath.Join(t.TempDir(), "data.json")}
	proposal, _ := a.createBooking(athlete, M{"coachId": "coach", "total": 2400, "time": nextSlot()})
	message := rows(a.chatWith(athlete, coach)["messages"])[0]
	if message["id"] != proposal["id"] {
		t.Fatal("chat card does not reference the booking")
	}
	c := &Request{Request: httptest.NewRequest(http.MethodPost, "/api/respond", nil),
		W: httptest.NewRecorder(), Path: "/api/respond", Coach: true, User: coach,
		Input: M{"id": message["id"], "action": "accept", "version": proposal["version"]}}
	if !a.handleBookings(c) {
		t.Fatal("coach booking action was not routed")
	}
	for _, user := range []M{athlete, coach} {
		bookings := a.listBookings(user)
		if len(bookings) != 1 || bookings[0]["status"] != "confirmed" {
			t.Fatalf("confirmed booking missing for %s: %#v", user["role"], bookings)
		}
	}
}

func TestCoachProposesNewTimeAndAthleteAccepts(t *testing.T) {
	athlete := M{"id": "athlete", "role": "athlete"}
	coach := M{"id": "coach", "role": "coach", "lineId": "coach-auth", "photo": "photo",
		"coach": M{"firstName": "Иван", "lastName": "Иванов", "sport": "Бокс",
			"specialty": "Бокс", "skills": "ОФП", "workHistory": "Клуб", "years": 3}}
	now := time.Now().UTC().Truncate(time.Second)
	original := now.Add(24 * time.Hour).Format(time.RFC3339)
	proposed := nextSlot()
	booking := M{"id": "proposal", "athleteId": "athlete", "coachId": "coach",
		"time": original, "price": 1200, "status": "pending", "version": 1, "agreed": []any{"athlete"}}
	a := App{db: M{"users": []M{athlete, coach}, "bookings": []M{booking}},
		stateFile: filepath.Join(t.TempDir(), "data.json")}

	a.respondBooking(coach, M{"id": "proposal", "action": "propose", "version": 1, "time": proposed, "price": 1200}, nil)
	pending := a.listBookings(athlete)[0]
	if pending["status"] != "pending" || !bookingTime(pending["time"]).Equal(bookingTime(proposed)) ||
		obj(pending["previous"])["time"] != original || !reflect.DeepEqual(vals(pending["agreed"]), []any{"coach"}) {
		t.Fatalf("new time should require athlete approval: %#v", pending)
	}
	expectBookingError(t, http.StatusBadRequest, func() {
		a.respondBooking(coach, M{"id": "proposal", "action": "accept", "version": 2}, nil)
	})
	expectBookingError(t, http.StatusConflict, func() {
		a.respondBooking(athlete, M{"id": "proposal", "action": "accept", "version": 1}, nil)
	})
	a.respondBooking(athlete, M{"id": "proposal", "action": "accept", "version": 2}, nil)
	for _, participant := range []M{athlete, coach} {
		result := a.listBookings(participant)[0]
		if !bookingTime(result["time"]).Equal(bookingTime(proposed)) || result["status"] != "confirmed" || num(result["price"]) != 1200 {
			t.Fatalf("new time not confirmed for %s: %#v", participant["role"], result)
		}
	}
}

func TestConfirmingBookingAddsOneTrainingReminderToChat(t *testing.T) {
	when := time.Now().Add(24 * time.Hour).UTC().Format(time.RFC3339)
	athlete := M{"id": "athlete", "role": "athlete", "lineId": "athlete-auth"}
	coach := M{"id": "coach", "role": "coach", "lineId": "coach-auth", "coach": M{"place": "Динамо"}}
	booking := M{"id": "book", "athleteId": "athlete", "coachId": "coach", "time": when, "price": 1000, "status": "pending", "version": 1, "agreed": []any{"coach"}}
	conversation := M{"athleteId": "athlete", "coachId": "coach", "messages": []M{}}
	a := &App{db: M{"users": []M{athlete, coach}, "bookings": []M{booking}, "conversations": []M{conversation}}, stateFile: filepath.Join(t.TempDir(), "state.json")}
	a.respondBooking(athlete, M{"id": "book", "action": "accept", "version": 1}, nil)
	messages := rows(a.chatWith(athlete, coach)["messages"])
	if len(messages) != 1 || !truth(messages[0]["notice"]) || !strings.Contains(str(messages[0]["text"]), "Динамо") || !strings.Contains(str(messages[0]["text"]), "Тренировка запланирована") {
		t.Fatalf("training reminder missing location/time: %#v", messages)
	}
	if num(rows(a.db["bookings"])[0]["remindedAt"]) == 0 {
		t.Fatal("booking reminder was not marked as sent")
	}
}

func nextSlot() string {
	return time.Now().In(moscow).AddDate(0, 0, 2).Format("2006-01-02") + "T10:30:00+03:00"
}
func TestVisitRolesAndSlotGrid(t *testing.T) {
	for m := 0; m < 1440; m++ {
		d := time.Date(2026, 1, 1, 0, m, 0, 0, moscow)
		if validSlot(d) != (m >= 480 && m <= 1230 && m%10 == 0) {
			t.Fatal(d)
		}
	}
	b := M{"id": "b", "time": time.Now().Add(time.Minute).Format(time.RFC3339), "athleteId": "a", "coachId": "c", "status": "confirmed"}
	a := App{db: M{"bookings": []M{b}}, stateFile: filepath.Join(t.TempDir(), "state.json")}
	u, c := M{"id": "a", "role": "athlete"}, M{"id": "c", "role": "coach"}
	if !truth(a.visits(u, c)[0]["qr"]) || truth(a.visits(c, u)[0]["qr"]) {
		t.Fatal("QR role")
	}
	input := M{"id": "b", "code": "wrong"}
	expectBookingError(t, 400, func() { a.checkVisit(c, input) })
	input["code"] = visitCode(str(a.db["visitKey"]), b)
	expectBookingError(t, 403, func() { a.checkVisit(u, input) })
	a.checkVisit(c, input)
	expectBookingError(t, 409, func() { a.checkVisit(c, input) })
	if truth(a.visits(u, c)[0]["qr"]) {
		t.Fatal("used code")
	}
}

func TestSlotRestAndExpiry(t *testing.T) {
	start := bookingTime(nextSlot())
	old := M{"coachId": "coach", "athleteId": "a", "time": nextSlot(), "status": "confirmed"}
	a := App{db: M{"bookings": []M{old}}}
	for _, diff := range []int{-150, -149, 0, 149, 150} {
		b := M{"coachId": "coach", "athleteId": "b", "time": start.Add(time.Minute * time.Duration(diff)).Format(time.RFC3339)}
		if diff == -150 || diff == 150 {
			a.available(b)
		} else {
			expectBookingError(t, 409, func() { a.available(b) })
		}
	}
	if activeVisit(old, start.Add(2*time.Hour)) {
		t.Fatal("expired")
	}
	old["status"] = "cancelled"
	if activeVisit(old, start) {
		t.Fatal("cancelled")
	}
}

func TestGroupOnlyAtSameStart(t *testing.T) {
	old := M{"coachId": "coach", "athleteId": "a", "time": nextSlot(), "status": "confirmed", "group": true}
	a := App{db: M{"bookings": []M{old}}}
	b := M{"coachId": "coach", "athleteId": "b", "time": nextSlot()}
	expectBookingError(t, 409, func() { a.available(b) })
	b["group"] = true
	a.available(b)
	b["athleteId"] = "a"
	expectBookingError(t, 409, func() { a.available(b) })
	b["athleteId"] = "b"
	b["time"] = bookingTime(nextSlot()).Add(10 * time.Minute).Format(time.RFC3339)
	expectBookingError(t, 409, func() { a.available(b) })
}

func TestGroupBookingFromCatalog(t *testing.T) {
	coach := M{"id": "c", "role": "coach", "lineId": "c-auth", "photo": "photo", "review": M{"status": "approved"}, "coach": M{"id": "c", "firstName": "Иван", "lastName": "Иванов", "sport": "Бокс", "specialty": "Бокс", "skills": "ОФП", "workHistory": "Клуб", "years": 3, "price": 1000}}
	completeMarketplaceFixture(coach)
	u, v := M{"id": "a", "role": "athlete", "lineId": "a-auth"}, M{"id": "b", "role": "athlete", "lineId": "b-auth"}
	a := App{db: M{"users": []M{coach, u, v}}, stateFile: filepath.Join(t.TempDir(), "data.json")}
	input := M{"coachId": "c", "total": 2000, "time": nextSlot(), "group": true}
	expectBookingError(t, 400, func() { a.createBooking(u, input) })
	obj(coach["coach"])["groupTraining"] = true
	for _, user := range []M{u, v} {
		b, _ := a.createBooking(user, input)
		a.respondBooking(coach, M{"id": b["id"], "action": "accept", "version": 1}, nil)
	}
	if num(a.coachStats(coach)["upcoming"]) != 1 || len(a.visits(coach, u)) != 1 || len(a.visits(coach, v)) != 1 {
		t.Fatal("group count")
	}
}
