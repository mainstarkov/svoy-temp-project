package main

import (
	"fmt"
	"github.com/pquerna/otp/totp"
	"io"
	"net/http"
	"net/http/httptest"
	"os"
	"strings"
	"testing"
	"time"
)

func beginTestFactor(t *testing.T, s *service, role, id string) *http.Cookie {
	rec := httptest.NewRecorder()
	r := httptest.NewRequest("POST", "/", nil)
	r.Header.Set("X-Aspart-House", role)
	if !s.startFactor(rec, r, id, false) || expected(t, rec, 200)["mfa"] != true {
		t.Fatal("no factor")
	}
	return rec.Result().Cookies()[0]
}
func TestAuthenticatorEnrollment(t *testing.T) {
	t.Setenv("SESSION_SECRET", strings.Repeat("a", 40))
	s, h := testService(t)
	if err := s.saveAccount(account{ID: "a", Email: "a@example.com", EmailVerified: true}); err != nil {
		t.Fatal(err)
	}
	ticket := beginTestFactor(t, s, "1", "a")
	headers := map[string]string{"X-Aspart-House": "1"}
	post := func(path, payload string) *httptest.ResponseRecorder {
		return perform(t, h, "POST", "/api/auth/factor/"+path, payload, headers, ticket)
	}
	headers["X-Aspart-House"] = "coach"
	expected(t, post("totp", "{}"), 410)
	ticket = beginTestFactor(t, s, "coach", "a")
	expected(t, post("totp", "{}"), 403)
	headers["X-Aspart-House"] = "1"
	ticket = beginTestFactor(t, s, "1", "a")
	secret := expected(t, post("totp", "{}"), 200)["secret"].(string)
	if secret == "" || expected(t, post("totp", "{}"), 200)["secret"] != secret {
		t.Fatal("key changed")
	}
	expected(t, post("confirm", `{"code":"abc"}`), 422)
	if len(s.sessions) != 0 {
		t.Fatal("session before MFA")
	}
	code, _ := totp.GenerateCode(secret, time.Now())
	data := `{"code":"` + code + `"}`
	res := post("confirm", data)
	expected(t, res, 200)
	expected(t, post("confirm", data), 410)
	raw, _ := os.ReadFile(s.store)
	if strings.Contains(string(raw), secret) || s.accounts[0].TOTPBox == "" {
		t.Fatal("secret storage")
	}
	ticket = beginTestFactor(t, s, "1", "a")
	expected(t, post("confirm", data), 422)
	if expected(t, post("totp", "{}"), 200)["secret"] != nil {
		t.Fatal("secret reissued")
	}
	expected(t, perform(t, h, "POST", "/api/auth/phone/captcha", `{"number":"79990000001"}`, headers, ticket), 403)
	for _, role := range []string{"1", "coach"} {
		headers["X-Aspart-House"] = role
		session := expected(t, perform(t, h, "GET", "/api/auth/session", "", headers, res.Result().Cookies()...), 200)
		if (session["account"] != nil) != (role == "1") {
			t.Fatal("wrong role")
		}
	}
}

type smsTransport struct {
	code     string
	approved bool
}

func (p *smsTransport) RoundTrip(req *http.Request) (*http.Response, error) {
	if req.URL.Host != "sms.ru" {
		return nil, fmt.Errorf("unexpected host")
	}
	var body string
	switch req.URL.Path {
	case "/my/senders":
		body = `{"status":"OK","status_code":100,"senders":[]}`
		if p.approved {
			body = `{"status":"OK","status_code":100,"senders":["Tempo"]}`
		}
	case "/my/balance":
		body = `{"status":"OK","balance":100}`
	case "/sms/cost", "/sms/send":
		if req.FormValue("from") != "Tempo" || req.FormValue("to") != "79990000001" {
			return nil, fmt.Errorf("incorrect sender or recipient")
		}
		body = `{"status":"OK","sms":{"79990000001":{"status":"OK","status_code":100,"sms":1,"cost":5,"sms_id":"test"}}}`
		if req.URL.Path == "/sms/send" {
			p.code = strings.Fields(req.FormValue("msg"))[0]
		}
	default:
		return nil, fmt.Errorf("unexpected path")
	}
	return &http.Response{StatusCode: 200, Body: io.NopCloser(strings.NewReader(body)), Header: make(http.Header)}, nil
}
func TestCoachEmailThenSMS(t *testing.T) {
	t.Setenv("SMSRU_API_ID", "local")
	t.Setenv("SMSRU_SENDER", "Tempo")
	provider := new(smsTransport)
	previous := http.DefaultTransport
	http.DefaultTransport = provider
	defer func() { http.DefaultTransport = previous }()
	if _, err := smsSender(); err == nil {
		t.Fatal("empty sender list")
	}
	provider.approved = true
	s, h := testService(t)
	var mail string
	s.deliver = func(_, code, _ string) error { mail = code; return nil }
	headers := map[string]string{"X-Aspart-House": "coach"}
	var ticket []*http.Cookie
	post := func(path, body string) *httptest.ResponseRecorder {
		return perform(t, h, "POST", "/api/auth/"+path, body, headers, ticket...)
	}
	id := expected(t, post("captcha/create", `{"intent":"register","email":"a@example.com","profile":{"firstName":"Иван","lastName":"Иванов","username":"coach_test"}}`), 201)["challengeId"].(string)
	s.captchas[id].digest = s.hash("email-captcha:" + id + ":123456")
	result := expected(t, post("captcha/verify", fmt.Sprintf(`{"challengeId":%q,"email":"a@example.com","code":"123456"}`, id)), 201)
	id = result["mailChallenge"].(map[string]any)["challengeId"].(string)
	data := func(code string) string { return fmt.Sprintf(`{"challengeId":%q,"code":%q}`, id, code) }
	res := post("email/verify", data(mail))
	ticket = res.Result().Cookies()
	if expected(t, res, 200)["mfa"] != true || len(s.sessions) != 0 {
		t.Fatal("missing second step")
	}
	expected(t, post("factor/totp", "{}"), 403)
	id = expected(t, post("phone/captcha", `{"number":"79990000001","sms":true}`), 201)["challengeId"].(string)
	s.phoneChallenges[id].Digest = s.hash("phone-captcha:" + id + ":123456")
	id = expected(t, post("phone/send", data("123456")), 201)["challengeId"].(string)
	if !sixDigits.MatchString(provider.code) || len(s.sessions) != 0 || s.accounts[0].VerifiedPhone != "" {
		t.Fatal("premature session or invalid delivery")
	}
	expected(t, post("phone/verify", data("000000")), 422)
	verified := post("phone/verify", data(provider.code))
	expected(t, verified, 200)
	if s.accounts[0].VerifiedPhone != "79990000001" || len(s.sessions) != 1 {
		t.Fatal("missing phone or session")
	}
	if expected(t, perform(t, h, "GET", "/api/auth/session", "", headers, verified.Result().Cookies()...), 200)["account"] == nil {
		t.Fatal("coach session unavailable")
	}
	expected(t, post("phone/verify", data(provider.code)), 410)
}

func TestBoundPhoneRequiredBeforeAddingAuthenticator(t *testing.T) {
	t.Setenv("SESSION_SECRET", strings.Repeat("x", 40))
	s, h := testService(t)
	if err := s.saveAccount(account{ID: "bound", Email: "a@example.com", EmailVerified: true, VerifiedPhone: "79990000001"}); err != nil {
		t.Fatal(err)
	}
	var sms string
	s.deliverSMS = func(_ string, otp string) error { sms = otp; return nil }
	headers := map[string]string{"X-Aspart-House": "athlete-new"}
	ticket := beginTestFactor(t, s, "athlete-new", "bound")
	post := func(path, payload string) *httptest.ResponseRecorder {
		return perform(t, h, "POST", "/api/auth/"+path, payload, headers, ticket)
	}
	expected(t, post("factor/totp", "{}"), 403)
	id := expected(t, post("phone/captcha", `{"number":"79990000001","sms":true,"setup":true}`), 201)["challengeId"].(string)
	s.phoneChallenges[id].Digest = s.hash("phone-captcha:" + id + ":123456")
	data := func(code string) string { return fmt.Sprintf(`{"challengeId":%q,"code":%q}`, id, code) }
	id = expected(t, post("phone/send", data("123456")), 201)["challengeId"].(string)
	if expected(t, post("phone/verify", data(sms)), 200)["phoneFirst"] != false || len(s.sessions) != 0 {
		t.Fatal("missing enrollment stage")
	}
	if expected(t, post("factor/totp", "{}"), 200)["secret"] == nil {
		t.Fatal("missing key")
	}
	s.factors[s.hashToken(ticket.Value)].until = time.Now().Add(-time.Second)
	expected(t, post("factor/state", "{}"), 410)
	if len(s.sessions) != 0 || s.accounts[0].TOTPBox != "" {
		t.Fatal("unconfirmed binding")
	}
}
