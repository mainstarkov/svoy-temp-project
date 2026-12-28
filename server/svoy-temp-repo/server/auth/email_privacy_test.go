package main

import (
	"fmt"
	"testing"
)

// Account existence must not be disclosed before the mailbox is proven.
func TestPublicEmailExistenceRequiresMailboxProof(t *testing.T) {
	s, handler := testService(t)
	if err := s.saveAccount(account{ID: "known", Email: "known@example.test", EmailVerified: true, Emails: []string{"known@example.test"}}); err != nil {
		t.Fatal(err)
	}
	var sentCode string
	s.deliver = func(_, code, _ string) error { sentCode = code; return nil }
	for _, intent := range []string{"login", "register"} {
		for _, email := range []string{"known@example.test", "unknown@example.test"} {
			body := fmt.Sprintf(`{"intent":%q,"email":%q,"profile":{"firstName":"Иван","lastName":"Иванов","username":"fresh_user"}}`, intent, email)
			captcha := expected(t, perform(t, handler, "POST", "/api/auth/captcha/create", body, nil), 201)
			if captcha["challengeId"] == nil || captcha["imageUrl"] == nil {
				t.Fatal("challenge must be available regardless of address existence")
			}
		}
	}
	// An unknown login becomes distinguishable only after the email code is verified.
	login := expected(t, perform(t, handler, "POST", "/api/auth/captcha/create", `{"intent":"login","email":"unknown@example.test"}`, nil), 201)
	id := login["challengeId"].(string)
	s.captchas[id].digest = s.hash("email-captcha:" + id + ":123456")
	mail := expected(t, perform(t, handler, "POST", "/api/auth/captcha/verify", fmt.Sprintf(`{"challengeId":%q,"email":"unknown@example.test","code":"123456"}`, id), nil), 201)
	mailID := mail["mailChallenge"].(map[string]any)["challengeId"].(string)
	expected(t, perform(t, handler, "POST", "/api/auth/email/verify", fmt.Sprintf(`{"challengeId":%q,"code":%q}`, mailID, sentCode), nil), 404)
}
