package main

import (
	"fmt"
	"testing"
)

func TestLoginLinkedOnly(t *testing.T) {
	s, h := testService(t)
	if err := s.saveAccount(account{ID: "test", VerifiedPhone: "79990000001", Email: "a@example.com", EmailVerified: true}); err != nil {
		t.Fatal(err)
	}
	var otp string
	s.deliverSMS = func(_ string, code string) error { otp = code; return nil }
	headers := map[string]string{"X-Svoy-Android-Client": "athlete", "X-Aspart-House": "1"}
	expected(t, perform(t, h, "POST", "/api/auth/phone/captcha", `{"number":"79990000001"}`, headers), 410)
	ticket := beginTestFactor(t, s, "1", "test")
	expected(t, perform(t, h, "POST", "/api/auth/phone/captcha", `{"number":"79990000002"}`, headers, ticket), 403)

	submit := func(path, body string, status int) map[string]any {
		return expected(t, perform(t, h, "POST", "/api/auth/phone/"+path, body, headers, ticket), status)
	}
	n := "79990000001"
	id := submit("captcha", fmt.Sprintf(`{"number":%q}`, n), 201)["challengeId"].(string)
	s.phoneChallenges[id].Digest = s.hash("phone-captcha:" + id + ":123456")
	payload := func(code string) string { return fmt.Sprintf(`{"challengeId":%q,"code":%q}`, id, code) }
	id = submit("send", payload("123456"), 201)["challengeId"].(string)
	submit("verify", payload("wrong"), 422)
	submit("verify", payload(otp), 200)
	submit("verify", payload(otp), 410)
	if len(s.sessions) != 1 {
		t.Fatal("session")
	}
}
