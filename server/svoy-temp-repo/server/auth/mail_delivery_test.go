package main

import (
	"encoding/json"
	"io"
	"net/http"
	"strings"
	"testing"
)

type mailTransport func(*http.Request) (*http.Response, error)

func (f mailTransport) RoundTrip(r *http.Request) (*http.Response, error) { return f(r) }

func TestCyxapukMail(t *testing.T) {
	t.Setenv("CYXAPUK_MAIL_FROM", "test@example.com")
	t.Setenv("CYXAPUK_MAIL_API_KEY", "test")
	original := http.DefaultTransport
	defer func() { http.DefaultTransport = original }()
	for _, surface := range []string{"", "athlete-new", "admin", "coach"} {
		var id, body string
		count := 0
		http.DefaultTransport = mailTransport(func(r *http.Request) (*http.Response, error) {
			count++
			b, _ := io.ReadAll(r.Body)
			key := r.Header.Get("Idempotency-Key")
			if key == "" || r.Header.Get("Authorization") != "Bearer test" || r.URL.Host != "smtp.id.cyxap.top" {
				t.Fatal("wrong request")
			}
			if count == 1 {
				id, body = key, string(b)
				return &http.Response{StatusCode: 408, Body: io.NopCloser(strings.NewReader(""))}, nil
			}
			if key != id || body != string(b) {
				t.Fatal("retry changed")
			}
			var m map[string]string
			if json.Unmarshal(b, &m) != nil || m["from"] != "test@example.com" || !strings.Contains(m["subject"], "Свой темп") || !strings.Contains(m["html"], "012345") || !strings.Contains(m["text"], "012345") {
				t.Fatal("bad message")
			}
			return &http.Response{StatusCode: 202, Body: io.NopCloser(strings.NewReader(`{"id":"example","status":"queued"}`))}, nil
		})
		if err := sendMail("user@example.com", "012345", surface); err != nil || count != 2 {
			t.Fatal(err, count)
		}
	}
	http.DefaultTransport = mailTransport(func(*http.Request) (*http.Response, error) {
		return &http.Response{StatusCode: 429, Body: io.NopCloser(strings.NewReader(""))}, nil
	})
	if sendMail("user@example.com", "012345", "") != errMailThrottled {
		t.Fatal("expected rate limit")
	}
}
