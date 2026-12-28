package main

import (
	"fmt"
	"io"
	"net/http"
	"net/http/httptest"
	"strings"
	"sync"
	"sync/atomic"
	"testing"
	"time"
)

// No network, paid calls or real recipients. Exercise the SMS.RU wire format
// and fail if either role quietly falls back to a phone call.
type groupSMS struct {
	delivered sync.Map
	sent      atomic.Int32
	reject    bool
}

func (g *groupSMS) RoundTrip(req *http.Request) (*http.Response, error) {
	if req.URL.Host != "sms.ru" || req.Method != "POST" || req.FormValue("api_id") != "test-key" {
		return nil, fmt.Errorf("unexpected provider")
	}
	var body string
	switch req.URL.Path {
	case "/my/balance":
		body = `{"status":"OK","balance":1000}`
	case "/sms/cost", "/sms/send":
		number := req.FormValue("to")
		if req.FormValue("from") != "" || number == "" {
			return nil, fmt.Errorf("incorrect default sender")
		}
		body = fmt.Sprintf(`{"status":"OK","status_code":100,"sms":{%q:{"status":"OK","status_code":"100","cost":0,"sms":1,"sms_id":"fixture"}}}`, number)
		if req.URL.Path == "/sms/send" {
			if g.reject {
				body = `{"status":"ERROR","status_code":206}`
			} else {
				code := strings.Fields(req.FormValue("msg"))[0]
				if !sixDigits.MatchString(code) {
					return nil, fmt.Errorf("missing otp")
				}
				g.sent.Add(1)
				g.delivered.Store(number, code)
			}
		}
	default:
		return nil, fmt.Errorf("unexpected provider path %s", req.URL.Path)
	}
	return &http.Response{StatusCode: 200, Body: io.NopCloser(strings.NewReader(body)), Header: make(http.Header)}, nil
}

func useGroupSMS(t *testing.T) *groupSMS {
	t.Helper()
	t.Setenv("SMSRU_API_ID", "test-key")
	t.Setenv("SMSRU_SENDER", "")
	t.Setenv("SMSRU_USER_LIMIT", "")
	t.Setenv("SMSRU_DAILY_LIMIT", "")
	g := new(groupSMS)
	previous := http.DefaultTransport
	http.DefaultTransport = g
	t.Cleanup(func() { http.DefaultTransport = previous })
	return g
}

func TestRegistrationAndLoginSameWiFi(t *testing.T) {
	g := useGroupSMS(t)
	s, h := testService(t)
	var inbox sync.Map
	s.deliver = func(mail, code, _ string) error { inbox.Store(mail, code); return nil }
	for _, intent := range []string{"register", "login"} {
		// Simulate a minute between rounds, retaining all rate-limit counters.
		if intent == "login" {
			for _, timestamps := range s.attempts {
				for j := range timestamps {
					timestamps[j] = timestamps[j].Add(-61 * time.Second)
				}
			}
		}
		var wg sync.WaitGroup
		for i := 0; i < 40; i++ {
			wg.Add(1)
			go func(i int) {
				defer wg.Done()
				mail := fmt.Sprintf("member%d@example.com", i)
				number := fmt.Sprintf("7999000%04d", i)
				surface := "1"
				if i%2 == 1 {
					surface = "coach"
				}
				headers := map[string]string{"X-Aspart-House": surface}
				var ticket []*http.Cookie
				post := func(path, body string) *httptest.ResponseRecorder {
					return perform(t, h, "POST", "/api/auth/"+path, body, headers, ticket...)
				}
				id := expected(t, post("captcha/create", fmt.Sprintf(`{"intent":%q,"email":%q,"profile":{"firstName":"Иван","lastName":"Иванов","username":"member_%d"}}`, intent, mail, i)), 201)["challengeId"].(string)
				s.mu.Lock()
				s.captchas[id].digest = s.hash("email-captcha:" + id + ":123456")
				s.mu.Unlock()
				result := expected(t, post("captcha/verify", fmt.Sprintf(`{"challengeId":%q,"email":%q,"code":"123456"}`, id, mail)), 201)
				id = result["mailChallenge"].(map[string]any)["challengeId"].(string)
				payload := func(code string) string { return fmt.Sprintf(`{"challengeId":%q,"code":%q}`, id, code) }
				code, _ := inbox.LoadAndDelete(mail)
				res := post("email/verify", payload(code.(string)))
				ticket = res.Result().Cookies()
				if expected(t, res, 200)["mfa"] != true {
					t.Error("missing MFA")
					return
				}
				id = expected(t, post("phone/captcha", fmt.Sprintf(`{"number":%q,"sms":true}`, number)), 201)["challengeId"].(string)
				s.mu.Lock()
				s.phoneChallenges[id].Digest = s.hash("phone-captcha:" + id + ":123456")
				s.mu.Unlock()
				sent := expected(t, post("phone/send", payload("123456")), 201)
				if sent["method"] != "sms" {
					t.Error("expected SMS")
					return
				}
				id = sent["challengeId"].(string)
				otp, _ := g.delivered.LoadAndDelete(number)
				verified := post("phone/verify", payload(otp.(string)))
				if expected(t, verified, 200)["verified"] != true {
					t.Error("not verified")
					return
				}
				expected(t, perform(t, h, "GET", "/api/auth/session", "", headers, verified.Result().Cookies()...), 200)
			}(i)
		}
		wg.Wait()
		if t.Failed() {
			return
		}
		t.Log(intent, len(s.accounts), "accounts", g.sent.Load(), "cumulative messages")
	}
	if g.sent.Load() != 80 || len(s.accounts) != 40 {
		t.Fatal("expected 40 registrations and 40 logins")
	}
}

func TestSMSLimitsAndRejection(t *testing.T) {
	g := useGroupSMS(t)
	g.reject = true
	s, _ := testService(t)
	t.Setenv("SMSRU_DAILY_LIMIT", "1")
	now := time.Now()
	w := httptest.NewRecorder()
	s.mu.Lock()
	s.issuePhoneSMS(w, "test", &phoneChallenge{AccountID: "a", Number: "79990000001", SMS: true}, now, "127.0.0.1")
	s.mu.Unlock()
	if w.Code != 502 || !strings.Contains(w.Body.String(), "SMS.RU") {
		t.Fatal(w.Code)
	}
	if ok, err := s.reservePaidSMS("a", "79990000001", now); !ok || err != nil {
		t.Fatal("explicit rejection used the budget", err)
	}
	if ok, err := s.reservePaidSMS("b", "79990000002", now); ok || err != nil {
		t.Fatal("budget exceeded", err)
	}
	t.Setenv("SMSRU_DAILY_LIMIT", "120")
	t.Setenv("SMSRU_USER_LIMIT", "1")
	for _, pair := range [][2]string{{"a", "79990000002"}, {"b", "79990000001"}} {
		if ok, err := s.reservePaidSMS(pair[0], pair[1], now); ok || err != nil {
			t.Fatal("per-user limit failed", err)
		}
	}
}

func TestSMSProfileBindingAndCooldown(t *testing.T) {
	g := useGroupSMS(t)
	s, h := testService(t)
	if err := s.saveAccount(account{ID: "member", Email: "member@example.com", EmailVerified: true, VerifiedPhone: "79990000005"}); err != nil {
		t.Fatal(err)
	}
	w := httptest.NewRecorder()
	if err := s.issueSession(w, httptest.NewRequest("GET", "/", nil), "member", false, "phone"); err != nil {
		t.Fatal(err)
	}
	headers := map[string]string{"X-Aspart-House": "1", "X-Svoy-Android-Client": "athlete", "X-Svoy-Approved-Phone-Account": "member"}
	post := func(path, payload string, want int) map[string]any {
		return expected(t, perform(t, h, "POST", "/api/account/phone/"+path, payload, headers, w.Result().Cookies()...), want)
	}
	start := func(want int) map[string]any {
		id := post("captcha", `{"number":"79990000006","sms":true}`, 201)["challengeId"].(string)
		s.phoneChallenges[id].Digest = s.hash("phone-captcha:" + id + ":123456")
		return post("send", fmt.Sprintf(`{"challengeId":%q,"code":"123456"}`, id), want)
	}
	id := start(201)["challengeId"].(string)
	start(429)
	if g.sent.Load() != 1 || s.accounts[0].VerifiedPhone != "79990000005" {
		t.Fatal("duplicate send or premature binding")
	}
	code, _ := g.delivered.Load("79990000006")
	post("verify", fmt.Sprintf(`{"challengeId":%q,"code":%q}`, id, code), 200)
	if s.accounts[0].VerifiedPhone != "79990000006" {
		t.Fatal("phone not linked")
	}
}
