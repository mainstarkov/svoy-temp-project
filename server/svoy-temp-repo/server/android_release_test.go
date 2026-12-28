package main

import (
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"testing"
)

func TestAnnounceAndroidRelease(t *testing.T) {
	for _, edition := range []string{"coach", "athlete"} {
		dir := t.TempDir()
		folder := filepath.Join(dir, edition)
		if err := os.Mkdir(folder, 0700); err != nil {
			t.Fatal(err)
		}
		write := func(name, content string) {
			if err := os.WriteFile(filepath.Join(folder, name), []byte(content), 0600); err != nil {
				t.Fatal(err)
			}
		}
		count := 0
		send := func(n string, v int) bool { count++; return n == edition && v == 209 && count > 1 }
		write("latest.json", `{"edition":"`+edition+`","versionCode":209,"versionName":"1.50.65"}`)
		if announceRelease(dir, edition, 208, send) != 208 || count != 0 {
			t.Fatal("missing apk")
		}
		write(edition+"-209.apk", "test")
		last := 208
		for _, want := range []int{208, 209, 209} {
			last = announceRelease(dir, edition, last, send)
			if last != want {
				t.Fatal("retry/dedup", last, want)
			}
		}
		write("latest.json", `{"edition":"incorrect","versionCode":210,"versionName":"test"}`)
		write(edition+"-210.apk", "test")
		if announceRelease(dir, edition, last, send) != 209 || count != 2 {
			t.Fatal("wrong edition or duplicate")
		}
		server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
			var p struct {
				Message struct {
					Topic string
					Data  map[string]string
				}
			}
			if json.NewDecoder(r.Body).Decode(&p) != nil || p.Message.Topic != "svtp_updates_"+edition || p.Message.Data["release"] != edition || p.Message.Data["version"] != "209" {
				t.Error("wrong topic or payload")
			}
		}))
		if !sendRelease(server.Client(), server.URL, edition, 209) {
			t.Fatal("send")
		}
		server.Close()
	}
}
