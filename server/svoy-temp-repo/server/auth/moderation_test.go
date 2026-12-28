package main

import (
	"fmt"
	"net/http"
	"strings"
	"testing"
)

func TestModerationAccountListDoesNotExposeCredentials(t *testing.T) {
	const secret = "local-test-secret-with-at-least-32-bytes"
	t.Setenv("SVOY_MODERATION_SECRET", secret)
	service, handler := testService(t)
	service.accounts = []account{{ID: "one", Email: "one@example.com", VerifiedPhone: "private-phone", TOTPBox: "private-secret", profile: profile{FirstName: "Анна", LastName: "Иванова"}}}
	const route, body = "/internal/moderation/account", `{"action":"list","page":1}`
	expected(t, perform(t, handler, http.MethodPost, route, body, nil), 403)
	response := perform(t, handler, http.MethodPost, route, body, map[string]string{"Authorization": "Bearer " + secret})
	expected(t, response, 200)
	if text := response.Body.String(); strings.Contains(text, "private-secret") || strings.Contains(text, "private-phone") || !strings.Contains(text, "one@example.com") {
		t.Fatalf("incorrect data exposure: %s", text)
	}
}

func TestModerationAccountLookupNeedsSecretAndReturnsOnlyProfileFields(t *testing.T) {
	const secret = "local-test-secret-with-at-least-32-bytes"
	t.Setenv("SVOY_MODERATION_SECRET", secret)
	service, handler := testService(t)
	service.accounts = []account{{ID: "one", Email: "private@example.com", VerifiedPhone: "private-phone", TOTPBox: "private-secret", profile: profile{FirstName: "Анна", LastName: "Иванова"}}}
	const route, body = "/internal/moderation/account", `{"action":"lookup","id":"one"}`
	expected(t, perform(t, handler, http.MethodPost, route, body, nil), 403)
	headers := map[string]string{"Authorization": "Bearer " + secret}
	response := perform(t, handler, http.MethodPost, route, body, headers)
	expected(t, response, 200)
	if text := response.Body.String(); strings.Contains(text, "private-") || !strings.Contains(text, "Анна") {
		t.Fatalf("incorrect lookup data: %s", text)
	}
	expected(t, perform(t, handler, http.MethodPost, route, `{"action":"lookup","id":"missing"}`, headers), 404)
}

func TestModeratedRegistrationEmailAndDeletion(t *testing.T) {
	const secret = "local-test-secret-with-at-least-32-bytes"
	t.Setenv("SVOY_MODERATION_SECRET", secret)
	service, handler := testService(t)
	var mailed string
	service.deliver = func(address, code, _ string) error {
		if address != "person@example.com" {
			t.Fatalf("mail sent to %s", address)
		}
		mailed = code
		return nil
	}
	headers := map[string]string{"Authorization": "Bearer " + secret}
	const route = "/internal/moderation/account"
	const registration = `{"action":"registration","email":"person@example.com","profile":{"firstName":"Иван","lastName":"Иванов","username":"person_test"}}`
	expected(t, perform(t, handler, http.MethodPost, route, registration, nil), 403)
	result := expected(t, perform(t, handler, http.MethodPost, route, registration, headers), 201)
	challenge := result["mailChallenge"].(map[string]any)["challengeId"]
	if len(service.accounts) != 0 || mailed == "" {
		t.Fatal("account created before confirmation or no code delivered")
	}
	attempt := fmt.Sprintf(`{"challengeId":%q,"code":%q}`, challenge, mailed)
	verified := perform(t, handler, http.MethodPost, "/api/auth/email/verify", attempt, nil)
	expected(t, verified, 201)
	owner := service.accounts[0]
	email := func(address string) string {
		return fmt.Sprintf(`{"action":"email","id":%q,"email":%q}`, owner.ID, address)
	}
	expected(t, perform(t, handler, http.MethodPost, route, email("new@example.com"), headers), 400)
	owner.Emails = append(owner.Emails, "new@example.com")
	if err := service.saveAccount(owner); err != nil {
		t.Fatal(err)
	}
	expected(t, perform(t, handler, http.MethodPost, route, email("new@example.com"), headers), 200)
	if service.accounts[0].Email != "new@example.com" {
		t.Fatal("verified address did not become the primary address")
	}
	deletion := fmt.Sprintf(`{"action":"delete","id":%q}`, owner.ID)
	expected(t, perform(t, handler, http.MethodPost, route, deletion, headers), 200)
	if len(service.accounts) != 0 || len(service.sessions) != 0 {
		t.Fatal("deleted account or session still present")
	}
	expected(t, perform(t, handler, http.MethodPost, route, deletion, headers), 200)
	expected(t, perform(t, handler, http.MethodPost, route, fmt.Sprintf(`{"action":"delete","id":%q,"requireExisting":true}`, owner.ID), headers), 404)
}
