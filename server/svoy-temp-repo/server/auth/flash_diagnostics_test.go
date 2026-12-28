package main

import (
	"bytes"
	"io"
	"log"
	"net/http"
	"strings"
	"testing"
)

type flashTransport string

func (f flashTransport) RoundTrip(r *http.Request) (*http.Response, error) {
	if r.URL.Host != "sms.ru" || r.URL.Path != "/code/call" || r.Method != "POST" {
		panic("unexpected request")
	}
	return &http.Response{StatusCode: 200, Header: make(http.Header), Body: io.NopCloser(strings.NewReader(string(f)))}, nil
}

func TestFlashCallDiagnostics(t *testing.T) {
	t.Setenv("SMSRU_API_ID", "test-key")
	transport := http.DefaultTransport
	output := log.Writer()
	defer func() { http.DefaultTransport = transport; log.SetOutput(output) }()
	for _, test := range []struct{ response, reference string }{
		{`{"status":"OK","code":"0421","call_id":"202650-1000002"}`, "202650-1000002"},
		{`{"status":"OK","code":"0421","call_id":"bad\\nrequest"}`, ""},
	} {
		var logs bytes.Buffer
		log.SetOutput(&logs)
		http.DefaultTransport = flashTransport(test.response)
		code, err := requestFlashCall("79990000001", "8.8.8.8")
		if err != nil || code != "0421" {
			t.Fatalf("call response rejected: %v", err)
		}
		line := logs.String()
		if !strings.Contains(line, "phone incoming call accepted") {
			t.Fatal("missing acceptance")
		}
		if strings.Contains(line, "79990000001") || strings.Contains(line, "0421") || strings.Contains(line, "bad") {
			t.Fatal("sensitive or untrusted content in log")
		}
		if test.reference != "" && !strings.Contains(line, test.reference) {
			t.Fatal("missing provider reference")
		}
	}
}
