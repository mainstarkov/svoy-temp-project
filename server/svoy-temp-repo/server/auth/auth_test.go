package main

import (
	"bytes"
	"encoding/json"
	"fmt"
	"image/png"
	"net/http"
	"net/http/httptest"
	"net/url"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"
)

func perform(t *testing.T, handler http.Handler, method, path, body string, headers map[string]string, cookies ...*http.Cookie) *httptest.ResponseRecorder {
	t.Helper()
	r := httptest.NewRequest(method, path, strings.NewReader(body))
	for key, value := range headers {
		r.Header.Set(key, value)
	}
	if body != "" {
		r.Header.Set("Content-Type", "application/json")
	}
	for _, value := range cookies {
		r.AddCookie(value)
	}
	out := httptest.NewRecorder()
	handler.ServeHTTP(out, r)
	return out
}
func expected(t *testing.T, response *httptest.ResponseRecorder, status int) map[string]any {
	t.Helper()
	if response.Code != status {
		t.Fatalf("status %d, want %d: %s", response.Code, status, response.Body)
	}
	result := make(map[string]any)
	if response.Body.Len() > 0 {
		if err := json.Unmarshal(response.Body.Bytes(), &result); err != nil {
			t.Fatalf("decode response: %v", err)
		}
	}
	return result
}
func testService(t *testing.T) (*service, http.Handler) {
	t.Helper()
	dir := t.TempDir()
	s, err := newService(filepath.Join(dir, "accounts.json"))
	if err != nil {
		t.Fatal(err)
	}
	return s, s.routes(dir)
}

func TestRegistrationRejectsSecondEmail(t *testing.T) {
	s, handler := testService(t)
	var sentCode string
	s.deliver = func(recipient, code, surface string) error { sentCode = code; return nil }
	result := expected(t, perform(t, handler, "POST", "/api/auth/captcha/create",
		`{"intent":"register","email":"Athlete@example.com","profile":{"firstName":"Иван","lastName":"Иванов","username":"athlete_test"}}`, nil), 201)
	id := result["challengeId"].(string)
	imageResult := perform(t, handler, "GET", result["imageUrl"].(string), "", nil)
	if imageResult.Code != 200 {
		t.Fatal(imageResult.Code)
	}
	image, err := png.Decode(bytes.NewReader(imageResult.Body.Bytes()))
	if err != nil || image.Bounds().Dx() == 0 {
		t.Fatalf("invalid CAPTCHA PNG: %v", err)
	}

	s.captchas[id].digest = s.hash("email-captcha:" + id + ":123456")
	verifyBody := fmt.Sprintf(`{"challengeId":%q,"email":"athlete@example.com","code":"123456"}`, id)
	mail := expected(t, perform(t, handler, "POST", "/api/auth/captcha/verify", verifyBody, nil), 201)
	expected(t, perform(t, handler, "POST", "/api/auth/captcha/verify", verifyBody, nil), 410)
	mailID := mail["mailChallenge"].(map[string]any)["challengeId"].(string)
	verifyEmail := fmt.Sprintf(`{"challengeId":%q,"code":%q}`, mailID, sentCode)
	registration := perform(t, handler, "POST", "/api/auth/email/verify", verifyEmail, nil)
	registered := expected(t, registration, 201)["account"].(map[string]any)
	sessionCookie := registration.Result().Cookies()[0]
	if !sessionCookie.HttpOnly || sessionCookie.Name != "line_session" {
		t.Fatal("session cookie missing")
	}
	expected(t, perform(t, handler, "POST", "/api/auth/email/verify", verifyEmail, nil), 410)
	account := expected(t, perform(t, handler, "GET", "/api/auth/session", "", nil, sessionCookie), 200)["account"].(map[string]any)
	if account["id"] != registered["id"] || account["email"] != "athlete@example.com" {
		t.Fatalf("unexpected account: %v", account)
	}

	expected(t, perform(t, handler, "POST", "/api/account/email/start", `{"email":"second@example.com"}`, nil, sessionCookie), 409)
	expected(t, perform(t, handler, "POST", "/api/auth/logout", "", nil, sessionCookie), 204)
	if value := expected(t, perform(t, handler, "GET", "/api/auth/session", "", nil, sessionCookie), 200)["account"]; value != nil {
		t.Fatal("session survived logout")
	}
	restarted, err := newService(s.store)
	if err != nil || restarted.byEmail("second@example.com") != nil {
		t.Fatalf("account was not persisted: %v", err)
	}
}

func TestGoogleOAuthThroughCoachSurface(t *testing.T) {
	t.Setenv("GOOGLE_CLIENT_ID", "fixture-client")
	t.Setenv("GOOGLE_CLIENT_SECRET", "fixture-secret")
	t.Setenv("COACH_APP_URL", "https://coach.example.test")
	t.Setenv("ATHLETE_APP_URL", "https://athlete.example.test")
	s, handler := testService(t)
	s.exchange = func(r *http.Request, flow oauthFlow, code, state, deviceID string) (identity, error) {
		if code != "fixture-code" || callbackURL(flow) != "https://coach.example.test/api/auth/oauth/google/callback" || flow.verifier == "" {
			return identity{}, fmt.Errorf("unexpected OAuth exchange")
		}
		return identity{Key: "google:fixture", Provider: "google", Email: "fixture@example.test", Verified: true, Name: "Иван Иванов"}, nil
	}
	headers := map[string]string{"X-Aspart-House": "coach"}
	start := perform(t, handler, "POST", "/api/auth/oauth/google/start", `{"link":false}`, headers)
	data := expected(t, start, 200)
	target, err := url.Parse(data["url"].(string))
	if err != nil {
		t.Fatal(err)
	}
	params := target.Query()
	if params.Get("redirect_uri") != "https://coach.example.test/api/auth/oauth/google/callback" || params.Get("code_challenge_method") != "S256" {
		t.Fatalf("unexpected OAuth URL: %v", target)
	}
	callbackPath := "/api/auth/oauth/google/callback?state=" + params.Get("state") + "&code=fixture-code"
	result := perform(t, handler, "GET", callbackPath, "", headers, start.Result().Cookies()...)
	if result.Code != 303 || result.Header().Get("Location") != "https://coach.example.test/account?auth=second_factor" {
		t.Fatalf("unexpected callback: %d %v", result.Code, result.Header())
	}
	if len(s.sessions) != 0 || len(s.factors) != 1 {
		t.Fatal("Google must require phone")
	}
	linked := publicAccount(&s.accounts[0]).(map[string]any)["identities"].([]map[string]string)[0]
	if linked["provider"] != "google" || linked["identityKey"] != "" {
		t.Fatal("public identity")
	}
	repeat := perform(t, handler, "GET", callbackPath, "", headers, start.Result().Cookies()...)
	if repeat.Header().Get("Location") != "/?auth=oauth_failed" {
		t.Fatal("callback state was not one-time")
	}
}

func TestOAuthSignInFindsExistingAccountFromLegacyStore(t *testing.T) {
	t.Setenv("GOOGLE_CLIENT_ID", "fixture-client")
	t.Setenv("GOOGLE_CLIENT_SECRET", "fixture-secret")
	t.Setenv("COACH_APP_URL", "https://coach.example.test")
	dir := t.TempDir()
	store := filepath.Join(dir, "accounts.json")
	legacy := account{profile: profile{FirstName: "Иван", LastName: "Иванов", Username: "legacy_user"},
		ID: "legacy-account-1", Email: "", EmailVerified: false, Emails: []string{},
		Identities: []identity{{Key: "google:legacy-subject", Provider: "google", Name: "Иван Иванов", Username: "legacy_user", Verified: true}},
		CreatedAt:  "2026-11-30T12:00:00.000Z"}
	data, err := json.Marshal([]account{legacy})
	if err != nil {
		t.Fatal(err)
	}
	if err = os.WriteFile(store, data, 0600); err != nil {
		t.Fatal(err)
	}
	s, err := newService(store)
	if err != nil {
		t.Fatal(err)
	}
	s.exchange = func(_ *http.Request, _ oauthFlow, code, _, _ string) (identity, error) {
		if code != "fixture-code" {
			return identity{}, fmt.Errorf("unexpected OAuth code")
		}
		item := legacy.Identities[0]
		item.Email = "legacy@example.com"
		return item, nil
	}
	s.oauthFlows["legacy-state"] = oauthFlow{provider: "google", surface: "coach", binding: "legacy-binding", expires: time.Now().Add(time.Minute)}
	response := perform(t, s.routes(dir), "GET", "/api/auth/oauth/google/callback?state=legacy-state&code=fixture-code",
		"", map[string]string{"X-Aspart-House": "coach"}, &http.Cookie{Name: "line_oauth", Value: "legacy-binding"})
	if response.Code != http.StatusSeeOther || response.Header().Get("Location") != "https://coach.example.test/account?auth=second_factor" {
		t.Fatalf("existing OAuth account was not reused: %d %s", response.Code, response.Header().Get("Location"))
	}
	if len(s.sessions) != 0 || len(s.factors) != 1 || len(s.accounts) != 1 || s.accounts[0].ID != legacy.ID || s.accounts[0].Email != "legacy@example.com" {
		t.Fatal("legacy account migration")
	}
}

func TestCaptchaRejectsOversizeJSON(t *testing.T) {
	_, handler := testService(t)
	expected(t, perform(t, handler, "POST", "/api/auth/captcha/create", `{"email":"`+strings.Repeat("a", 17000)+`"}`, nil), 413)
}

func TestOAuthUsesVerifiedEmailAccountWithSingleProvider(t *testing.T) {
	t.Setenv("GOOGLE_CLIENT_ID", "fixture-client")
	t.Setenv("GOOGLE_CLIENT_SECRET", "fixture-secret")
	s, handler := testService(t)
	const email = "fixture@example.test"
	initial := account{ID: "existing-account", Email: email, EmailVerified: true, Emails: []string{email}}
	if err := s.saveAccount(initial); err != nil {
		t.Fatal(err)
	}
	signIn := func(key string, verified bool) string {
		t.Helper()
		s.exchange = func(*http.Request, oauthFlow, string, string, string) (identity, error) {
			return identity{Key: key, Provider: "google", Email: email, Verified: verified}, nil
		}
		start := perform(t, handler, "POST", "/api/auth/oauth/google/start", `{"link":false}`, nil)
		target, err := url.Parse(expected(t, start, 200)["url"].(string))
		if err != nil {
			t.Fatal(err)
		}
		path := "/api/auth/oauth/google/callback?code=fixture&state=" + target.Query().Get("state")
		result := perform(t, handler, "GET", path, "", nil, start.Result().Cookies()...)
		if result.Code != 303 {
			t.Fatalf("callback status = %d", result.Code)
		}
		return result.Header().Get("Location")
	}
	if got := signIn("google:unverified", false); got != "/?auth=email_unverified" {
		t.Fatalf("unverified email returned %q", got)
	}
	if got := signIn("google:first", true); got != "/?auth=signed_in" {
		t.Fatalf("verified email returned %q", got)
	}
	if got := signIn("google:second", true); got != "/?auth=already_used" {
		t.Fatalf("additional identity returned %q", got)
	}
	matching := s.byEmail(email)
	if matching.ID != initial.ID || len(matching.Identities) != 1 || matching.Identities[0].Key != "google:first" {
		t.Fatal("the existing account was not preserved with one identity")
	}
}

func TestSessionSurvivesRestartAndLogout(t *testing.T) {
	t.Setenv("SESSION_SECRET", "test-persistent-secret")
	s, _ := testService(t)
	if err := s.saveAccount(account{ID: "test-account"}); err != nil {
		t.Fatal(err)
	}
	signedIn := httptest.NewRecorder()
	if err := s.signIn(signedIn, httptest.NewRequest("GET", "/", nil), "test-account"); err != nil {
		t.Fatal(err)
	}
	cookie := signedIn.Result().Cookies()[0]
	if cookie.MaxAge != 30*24*60*60 {
		t.Fatalf("unexpected cookie lifetime: %d", cookie.MaxAge)
	}
	restarted, err := newService(s.store)
	if err != nil {
		t.Fatal(err)
	}
	handler := restarted.routes(t.TempDir())
	if expected(t, perform(t, handler, "GET", "/api/auth/session", "", nil, cookie), 200)["account"] == nil {
		t.Fatal("session disappeared after restart")
	}
	expected(t, perform(t, handler, "POST", "/api/auth/logout", "", nil, cookie), 204)
	restarted, err = newService(s.store)
	if err != nil {
		t.Fatal(err)
	}
	handler = restarted.routes(t.TempDir())
	if expected(t, perform(t, handler, "GET", "/api/auth/session", "", nil, cookie), 200)["account"] != nil {
		t.Fatal("logged-out session returned after restart")
	}
}

func TestAdminEmailLoginChecksAllowlistAndSurface(t *testing.T) {
	s, handler := testService(t)
	const email = "admin@example.com"
	const accountID = "admin-test"
	if err := s.saveAccount(account{ID: accountID, Email: email, EmailVerified: true, Emails: []string{email}}); err != nil {
		t.Fatal(err)
	}
	var otp string
	s.deliver = func(_, code, _ string) error {
		otp = code
		return nil
	}
	headers := map[string]string{"X-Svoy-Admin-Surface": "1"}
	const create = "/api/auth/captcha/create"
	const request = `{"intent":"login","email":"admin@example.com"}`
	expected(t, perform(t, handler, "POST", create, request, headers), 403)
	headers["X-Svoy-Admin-IDs"] = accountID
	result := expected(t, perform(t, handler, "POST", create, request, headers), 201)
	id := result["challengeId"].(string)
	if result["maxAttempts"] != float64(3) {
		t.Fatalf("unexpected attempt limit: %v", result["maxAttempts"])
	}
	s.captchas[id].digest = s.hash("email-captcha:" + id + ":234ABCDE")
	captcha := fmt.Sprintf(`{"challengeId":%q,"email":%q,"code":"234abcde"}`, id, email)
	expected(t, perform(t, handler, "POST", "/api/auth/captcha/verify", captcha, nil), 403)
	mail := expected(t, perform(t, handler, "POST", "/api/auth/captcha/verify", captcha, headers), 201)
	mailID := mail["mailChallenge"].(map[string]any)["challengeId"].(string)
	if !verificationFormat(true, otp) || len(otp) != 8 {
		t.Fatal("expected an eight-character mail code")
	}
	verify := fmt.Sprintf(`{"challengeId":%q,"code":%q}`, mailID, otp)
	expected(t, perform(t, handler, "POST", "/api/auth/email/verify", verify, nil), 403)
	headers["X-Svoy-Admin-IDs"] = "another-account"
	expected(t, perform(t, handler, "POST", "/api/auth/email/verify", verify, headers), 403)
	headers["X-Svoy-Admin-IDs"] = accountID
	response := perform(t, handler, "POST", "/api/auth/email/verify", verify, headers)
	expected(t, response, 200)
	cookies := response.Result().Cookies()
	if len(cookies) != 1 {
		t.Fatal("expected an admin session after email verification")
	}
	if cookies[0].MaxAge != int(adminSessionLifetime.Seconds()) {
		t.Fatalf("admin cookie is not persistent for the configured duration: %d", cookies[0].MaxAge)
	}
	t.Setenv("SESSION_SECRET", string(s.secret))
	restarted, err := newService(s.store)
	if err != nil {
		t.Fatal(err)
	}
	admin := expected(t, perform(t, restarted.routes(t.TempDir()), "GET", "/api/auth/session", "", headers, cookies...), 200)
	if admin["adminEmailUntil"] == nil {
		t.Fatal("missing admin session expiry")
	}
	public := expected(t, perform(t, handler, "GET", "/api/auth/session", "", nil, cookies...), 200)
	if public["account"] != nil {
		t.Fatal("admin session worked on the public site")
	}
	expected(t, perform(t, handler, "POST", "/api/auth/email/verify", verify, headers), 410)
	expected(t, perform(t, handler, "POST", "/api/auth/admin/totp", "{}", headers), 404)
}
