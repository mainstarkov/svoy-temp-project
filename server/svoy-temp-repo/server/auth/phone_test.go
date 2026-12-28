package main

import (
	"crypto/hmac"
	"crypto/sha256"
	"encoding/hex"
	"fmt"

	"net/http"
	"net/http/httptest"
	"testing"
	"time"
)

func TestPhoneDailyLimitsPersist(t *testing.T) {
	t.Setenv("SESSION_SECRET", "phone-test-stable-secret")
	s, _ := testService(t)
	now := time.Date(2026, 12, 14, 18, 0, 0, 0, time.UTC)
	reserve := func(service *service, account, number string, at time.Time, want bool) {
		t.Helper()
		got, err := service.reservePhoneSMS(account, number, at)
		if err != nil || got != want {
			t.Fatalf("reserve = %v, %v, want %v", got, err, want)
		}
	}
	for i := 0; i < dailyPhoneLimit; i++ {
		reserve(s, "coach-a", "79990000001", now, true)
	}
	reserve(s, "coach-a", "79990000002", now, false)
	reopened, err := newService(s.store)
	if err != nil {
		t.Fatal(err)
	}
	reserve(reopened, "coach-c", "79990000001", now, false)
	reserve(reopened, "coach-c", "79990000001", now.Add(3*time.Hour), true)

}

func TestCannotTransferSecondFactor(t *testing.T) {
	s, handler := testService(t)
	for _, id := range []string{"old", "new", "other"} {
		a := account{ID: id, Email: id + "@example.com", EmailVerified: true}
		if id == "old" {
			a.VerifiedPhone = "79990000001"
		}
		if err := s.saveAccount(a); err != nil {
			t.Fatal(err)
		}
	}
	newSession := func(id string) *http.Cookie {
		rec := httptest.NewRecorder()
		if err := s.issueSession(rec, httptest.NewRequest(http.MethodGet, "http://example.test/", nil), id, false, "phone"); err != nil {
			t.Fatal(err)
		}
		return rec.Result().Cookies()[0]
	}
	newCookie, otherCookie := newSession("new"), newSession("other")
	calls := 0
	var otp string
	s.deliverSMS = func(_ string, value string) error { calls++; otp = value; return nil }
	headers := map[string]string{"X-Aspart-House": "coach"}
	expected(t, perform(t, handler, "GET", "/api/account/phone", "", headers, newCookie), 403)
	headers["X-Svoy-Approved-Phone-Account"] = "new"
	expected(t, perform(t, handler, "POST", "/api/account/phone/captcha", `{"number":"8 (999) 000-00-01"}`, headers, newCookie), 409)
	if calls != 0 || otp != "" || s.phoneOwner("79990000001") != "old" {
		t.Fatal("cannot transfer another second factor")
	}
	expected(t, perform(t, handler, "POST", "/api/account/phone/captcha", `{"number":"79990000002"}`, headers, otherCookie), 403)
}

func TestPhoneFourDigitCallCode(t *testing.T) {
	s, handler := testService(t)
	a := account{ID: "coach", Email: "coach@example.com", EmailVerified: true}
	if err := s.saveAccount(a); err != nil {
		t.Fatal(err)
	}
	rec := httptest.NewRecorder()
	if err := s.issueSession(rec, httptest.NewRequest(http.MethodGet, "http://example.test/", nil), "coach", false, "phone"); err != nil {
		t.Fatal(err)
	}
	cookie := rec.Result().Cookies()[0]
	s.deliverSMS = func(string, string) error { return nil }
	id := "call-test"
	s.phoneChallenges[id] = &phoneChallenge{AccountID: "coach", Number: "79990000001", Stage: "sms", CodeLength: 4,
		Digest: s.hash("phone-sms:" + id + ":0123"), Expires: time.Now().Add(time.Minute)}
	headers := map[string]string{"X-Aspart-House": "coach", "X-Svoy-Approved-Phone-Account": "coach"}
	expected(t, perform(t, handler, "POST", "/api/account/phone/verify", `{"challengeId":"call-test","code":"012345"}`, headers, cookie), 400)
	expected(t, perform(t, handler, "POST", "/api/account/phone/verify", `{"challengeId":"call-test","code":"1111"}`, headers, cookie), 422)
	expected(t, perform(t, handler, "POST", "/api/account/phone/verify", `{"challengeId":"call-test","code":"0123"}`, headers, cookie), 200)
	if s.phoneOwner("79990000001") != "coach" {
		t.Fatal("phone not confirmed")
	}
	expected(t, perform(t, handler, "POST", "/api/account/phone/verify", `{"challengeId":"call-test","code":"0123"}`, headers, cookie), 410)
}

func TestCoachPhoneTrustedSiteSession(t *testing.T) {
	secret := "test-secret-at-least-thirty-two-characters"
	t.Setenv("SVOY_MODERATION_SECRET", secret)
	s, handler := testService(t)
	if err := s.saveAccount(account{ID: "coach", Email: "coach@example.com", EmailVerified: true}); err != nil {
		t.Fatal(err)
	}
	headers := map[string]string{"X-Aspart-House": "coach", "X-Svoy-Approved-Phone-Account": "coach"}
	expected(t, perform(t, handler, "GET", "/api/account/phone", "", headers), 401)
	stamp := fmt.Sprint(time.Now().Unix())
	mac := hmac.New(sha256.New, []byte(secret))
	mac.Write([]byte("coach\n" + stamp + "\nGET\n/api/account/phone"))
	headers["X-Svoy-Phone-Time"] = stamp
	headers["X-Svoy-Phone-Proof"] = hex.EncodeToString(mac.Sum(nil))
	expected(t, perform(t, handler, "GET", "/api/account/phone", "", headers), 200)
	headers["X-Svoy-Approved-Phone-Account"] = "other"
	expected(t, perform(t, handler, "GET", "/api/account/phone", "", headers), 401)
}

func TestProviderStatusFormats(t *testing.T) {
	for _, raw := range []string{"401", "\"401\""} {
		if got := providerCode([]byte(raw)); got != "401" {
			t.Fatalf("status %q yielded %q", raw, got)
		}
	}
	if providerCode([]byte("400")) == "401" {
		t.Fatal("unconfirmed accepted")
	}
}

func TestPaidCallQuotaSeparate(t *testing.T) {
	s, _ := testService(t)
	now := time.Now()
	for i := 0; i < dailyPhoneLimit; i++ {
		if ok, err := s.reservePhoneSMS("coach", "79990000001", now); !ok || err != nil {
			t.Fatal(ok, err)
		}
	}
	if ok, err := s.reservePaidPhoneCall("coach", "79990000001", now); !ok || err != nil {
		t.Fatal(ok, err)
	}
	if ok, err := s.reservePaidPhoneCall("coach", "79990000002", now); !ok || err != nil {
		t.Fatal(ok, err)
	}
	if ok, err := s.reservePaidPhoneCall("coach", "79990000003", now); ok || err != nil {
		t.Fatal("paid limit", ok, err)
	}
}
