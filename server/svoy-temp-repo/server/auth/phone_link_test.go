package main

import (
	"fmt"
	"io"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
	"time"
)

type phoneFixture struct{ confirmed bool }

func (p *phoneFixture) RoundTrip(req *http.Request) (*http.Response, error) {
	if req.URL.Host != "sms.ru" {
		return nil, fmt.Errorf("unexpected provider")
	}
	var body string
	switch req.URL.Path {
	case "/callcheck/add":
		body = `{"status":"OK","status_code":100,"check_id":"123-456","call_phone":"+74950000000"}`
	case "/callcheck/status":
		if req.URL.Query().Get("check_id") != "123-456" {
			return nil, fmt.Errorf("wrong id")
		}
		status := 400
		if p.confirmed {
			status = 401
		}
		body = fmt.Sprintf(`{"status":"OK","status_code":100,"check_status":"%d"}`, status)
	default:
		return nil, fmt.Errorf("unexpected operation")
	}
	return &http.Response{StatusCode: 200, Body: io.NopCloser(strings.NewReader(body)), Header: make(http.Header)}, nil
}

func TestPhoneLinkAndLoginAfterPaidLimit(t *testing.T) {
	t.Setenv("SMSRU_API_ID", "local-test")
	provider := new(phoneFixture)
	previous := http.DefaultTransport
	http.DefaultTransport = provider
	defer func() { http.DefaultTransport = previous }()
	s, h := testService(t)
	s.deliverSMS = nil
	const number = "79990000001"
	if err := s.saveAccount(account{ID: "qa", Email: "qa@example.com", EmailVerified: true, VerifiedPhone: "79990000002"}); err != nil {
		t.Fatal(err)
	}
	rec := httptest.NewRecorder()
	if err := s.issueSession(rec, httptest.NewRequest("GET", "/", nil), "qa", false, "phone"); err != nil {
		t.Fatal(err)
	}
	cookie := rec.Result().Cookies()[0]
	for i := 0; i < 3; i++ {
		allowed, err := s.reservePaidPhoneCall("qa", number, time.Now())
		if err != nil || allowed != (i < 2) {
			t.Fatalf("paid reserve %d = %v %v", i, allowed, err)
		}
	}
	headers := map[string]string{"X-Aspart-House": "1", "X-Svoy-Android-Client": "athlete", "X-Svoy-Approved-Phone-Account": "qa"}
	const data = `{"number":"79990000001","callCheck":true}`
	for _, kind := range []string{"account", "auth"} {
		provider.confirmed = false
		var cookies []*http.Cookie
		if kind == "account" {
			cookies = append(cookies, cookie)
		} else {
			headers = map[string]string{"X-Svoy-Android-Client": "athlete", "X-Aspart-House": "1"}
			cookies = append(cookies, beginTestFactor(t, s, "1", "qa"))
		}
		post := func(path, payload string, want int) map[string]any {
			t.Helper()
			return expected(t, perform(t, h, "POST", "/api/"+kind+"/phone/"+path, payload, headers, cookies...), want)
		}
		post("captcha", `{"number":"79990000001","callCheck":true,"sms":true}`, 400)
		id := post("captcha", data, 201)["challengeId"].(string)
		s.phoneChallenges[id].Digest = s.hash("phone-captcha:" + id + ":123456")
		sent := post("send", fmt.Sprintf(`{"challengeId":%q,"code":"123456"}`, id), 201)
		if sent["method"] != "callcheck" {
			t.Fatal("wrong method")
		}
		id = sent["challengeId"].(string)
		payload := fmt.Sprintf(`{"challengeId":%q}`, id)
		post("verify", payload, 422)
		if len(s.sessions) != 1 || kind == "account" && s.phoneOwner("79990000002") != "qa" {
			t.Fatal("unconfirmed change")
		}
		s.phoneChallenges[id].LastCheck = time.Time{}
		provider.confirmed = true
		result := post("verify", payload, 200)
		post("verify", payload, 410)
		if kind == "account" {
			if result["phone"] != number || s.phoneOwner(number) != "qa" {
				t.Fatal("missing phone")
			}
			post("captcha", data, 409)
			coach := map[string]string{"X-Aspart-House": "coach", "X-Svoy-Android-Client": "coach", "X-Svoy-Approved-Phone-Account": "qa"}
			if expected(t, perform(t, h, "GET", "/api/account/phone", "", coach, cookie), 200)["phone"] != number {
				t.Fatal("not shared")
			}
		} else if result["verified"] != true || len(s.sessions) != 2 {
			t.Fatal("login failed")
		}
	}
}
