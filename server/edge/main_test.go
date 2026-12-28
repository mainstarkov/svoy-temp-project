package main

import (
	"fmt"
	"net/http/httptest"
	"testing"
	"time"
)

func TestLimits(t *testing.T) {
	l := &limiter{entries: make(map[key]bucket)}
	for i := 0; i < 9; i++ {
		r := httptest.NewRequest("GET", "/api/chat/send?x=3", nil)
		r.Header.Set("X-Edge-Client", "192.0.2.1")
		r.Header.Set("X-Edge-Method", "POST")
		w := httptest.NewRecorder()
		l.ServeHTTP(w, r)
		if (i < 8) != (w.Code == 204) || i == 8 && w.Code != 429 {
			t.Fatal(i, w.Code)
		}
	}
	now := time.Now()
	var id [32]byte
	if !l.allow(id, "test", 1, 2, now) || l.allow(id, "test", 1, 2, now) || !l.allow(id, "test", 1, 2, now.Add(time.Minute)) {
		t.Fatal("refill")
	}
}

func TestCostlyRoutes(t *testing.T) {
	for path, want := range map[string]string{
		"/api/auth/phone/captcha": "captcha", "/api/auth/captcha/create": "captcha",
		"/api/auth/phone/send": "sendcode", "/api/account/phone/send": "sendcode", "/api/auth/email/resend": "sendcode",
		"/api/auth/phone/verify": "verify", "/api/auth/captcha/verify": "verify", "/api/account/phone/verify": "phonecheck",
	} {
		if got, _, _ := policy(path, "POST"); got != want {
			t.Errorf("%s: %s", path, got)
		}
	}
}
func TestSharedBudgetRecoversAndIsolates(t *testing.T) {
	l := &limiter{entries: make(map[key]bucket)}
	now := time.Now()
	for i := 0; i < 100; i++ {
		if !l.shared("sendcode", now) {
			t.Fatal(i)
		}
	}
	if l.shared("sendcode", now) || !l.shared("read", now) || !l.shared("verify", now) || !l.shared("sendcode", now.Add(time.Second)) {
		t.Fatal("isolation or recovery")
	}
}
func TestPhoneThrottle(t *testing.T) {
	l := &limiter{entries: make(map[key]bucket)}
	for i := 0; i <= 81; i++ {
		ip := fmt.Sprintf("2001:db8::%x", i+1)
		if i == 81 {
			ip = "2001:db8:1::1"
		}
		r := httptest.NewRequest("GET", "/api/auth/phone/send", nil)
		r.Header.Set("X-Edge-Client", ip)
		r.Header.Set("X-Edge-Method", "POST")
		w := httptest.NewRecorder()
		l.ServeHTTP(w, r)
		if i == 80 {
			if w.Code != 429 || w.Header().Get("Retry-After") == "" {
				t.Fatal(w.Code)
			}
		} else if w.Code != 204 {
			t.Fatal(i, w.Code)
		}
	}
}

func TestSessionBudgetAcrossNetworks(t *testing.T) {
	l := &limiter{entries: make(map[key]bucket)}
	for i, ip := range []string{"192.0.2.1", "192.0.2.2", "192.0.2.3", "192.0.2.4"} {
		r := httptest.NewRequest("GET", "/api/auth/email/resend", nil)
		r.Header.Set("X-Edge-Client", ip)
		r.Header.Set("X-Edge-Method", "POST")
		r.Header.Set("Cookie", "aspart=example-test-session")
		w := httptest.NewRecorder()
		l.ServeHTTP(w, r)
		if (i < 3 && w.Code != 204) || (i == 3 && w.Code != 429) {
			t.Fatal(i, w.Code)
		}
	}
}

func TestConcurrentBudget(t *testing.T) {
	l := &limiter{entries: make(map[key]bucket)}
	now := time.Now()
	results := make(chan bool, 220)
	for i := 0; i < 220; i++ {
		go func() { results <- l.shared("captcha", now) }()
	}
	count := 0
	for i := 0; i < 220; i++ {
		if <-results {
			count++
		}
	}
	if count != 200 {
		t.Fatal(count)
	}
}

func TestExpiredEntries(t *testing.T) {
	l := &limiter{entries: make(map[key]bucket)}
	now := time.Now()
	l.allow([32]byte{1}, "write", 2, 4, now)
	l.allow([32]byte{2}, "read", 2, 4, now.Add(11*time.Minute))
	if len(l.entries) != 1 {
		t.Fatal("expired entry still present")
	}
}
func TestSharedWifi(t *testing.T) {
	l := &limiter{entries: make(map[key]bucket)}
	for round := 0; round < 2; round++ {
		for i := 0; i < 40; i++ {
			for _, route := range []string{"session", "captcha/create", "captcha/verify", "email/verify", "phone/captcha", "phone/send", "phone/verify"} {
				r := httptest.NewRequest("GET", "/api/auth/"+route, nil)
				r.Header.Set("X-Edge-Client", "192.0.2.10")
				r.Header.Set("X-Edge-Method", "POST")
				r.Header.Set("Cookie", fmt.Sprintf("line_factor=test-ticket-%d-%d", round, i))
				w := httptest.NewRecorder()
				l.ServeHTTP(w, r)
				if w.Code != 204 {
					t.Fatalf("round %d user %d %s: %d", round, i, route, w.Code)
				}
			}
		}
	}
}
