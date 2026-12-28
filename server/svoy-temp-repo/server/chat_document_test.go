package main

import (
	"bytes"
	"encoding/base64"
	"encoding/json"
	"image"
	"image/jpeg"
	"net/http"
	"net/http/httptest"
	"os"
	"strings"
	"testing"
	"time"
)

type attachmentRecorder struct {
	*httptest.ResponseRecorder
	app    *App
	locked bool
}

func (w *attachmentRecorder) Write(b []byte) (int, error) {
	if w.app.mu.TryLock() {
		w.app.mu.Unlock()
	} else {
		w.locked = true
	}
	return w.ResponseRecorder.Write(b)
}

func TestChatDocuments(t *testing.T) {
	a, u, peer := guardFixture(t)
	a.sessions = map[string]M{"test": {"lineId": u["lineId"], "role": "athlete", "userId": u["id"], "expires": time.Now().Add(time.Hour).UnixMilli()}}
	submit := func(doc M, code int, session bool) {
		t.Helper()
		body, _ := json.Marshal(M{"id": id(), "peer": peer["id"], "text": "План", "document": doc})
		r := httptest.NewRequest("POST", "https://svtp.duckdns.org/api/chat/send", bytes.NewReader(body))
		r.Header.Set("Origin", "https://svtp.duckdns.org")
		r.Header.Set("X-Svoy-Document", "1")
		if session {
			r.AddCookie(&http.Cookie{Name: "aspart", Value: "test"})
		}
		w := httptest.NewRecorder()
		a.ServeHTTP(w, r)
		if w.Code != code {
			t.Fatalf("status %d expected %d: %.160s", w.Code, code, w.Body.String())
		}
	}
	text := "Бег 15 минут\n" + strings.Repeat("x", 1100000)
	txt := M{"name": "План.txt", "text": base64.StdEncoding.EncodeToString([]byte(text))}
	submit(txt, 401, false)
	submit(txt, 201, true)
	msg := rows(a.chatWith(u, peer)["messages"])[0]
	if msg["document"] != nil || obj(msg["file"])["name"] != "План.txt" {
		t.Fatal("unexpected file data")
	}
	key := str(obj(msg["file"])["id"])
	url := "/api/chat/attachment?id=" + key
	if chatTestCall(t, a, "GET", url, peer, false, nil, 200) != text {
		t.Fatal("wrong file")
	}
	r := httptest.NewRequest("GET", "https://svtp.duckdns.org"+url, nil)
	r.AddCookie(&http.Cookie{Name: "aspart", Value: "test"})
	w := &attachmentRecorder{ResponseRecorder: httptest.NewRecorder(), app: a}
	a.ServeHTTP(w, r)
	if w.locked || w.Code != 200 || w.Body.String() != text {
		t.Fatalf("attachment streaming failed: locked=%v status=%d", w.locked, w.Code)
	}
	for name, want := range map[string]string{
		"Content-Type":            "text/plain; charset=utf-8",
		"X-Content-Type-Options":  "nosniff",
		"Cache-Control":           "private, no-store",
		"Content-Security-Policy": "sandbox",
	} {
		if !strings.Contains(w.Header().Get(name), want) {
			t.Errorf("missing attachment header %s", name)
		}
	}
	chatTestCall(t, a, "GET", url, nil, false, nil, 404)
	chatTestCall(t, a, "GET", url, M{"id": id(), "lineId": "stranger"}, false, nil, 404)
	var sample bytes.Buffer
	jpeg.Encode(&sample, image.NewRGBA(image.Rect(0, 0, 50, 80)), nil)
	page := base64.StdEncoding.EncodeToString(sample.Bytes())
	pdf := M{"name": "Plan.pdf", "pages": []string{page, page}}
	if file := os.Getenv("TEST_CHAT_PDF"); file != "" {
		data, e := os.ReadFile(file)
		if e != nil {
			t.Fatal(e)
		}
		pdf = M{}
		if err := json.Unmarshal(data, &pdf); err != nil {
			t.Fatal(err)
		}
	}
	submit(pdf, 201, true)
	meta := obj(rows(a.chatWith(u, peer)["messages"])[1]["file"])
	content := chatTestCall(t, a, "GET", "/api/chat/attachment?id="+str(meta["id"]), peer, false, nil, 200)
	if !strings.HasPrefix(content, "%PDF-") || !strings.Contains(content, "/Count 2 ") || len(content) != int(num(meta["size"])) {
		t.Fatal("invalid PDF")
	}
	if target := os.Getenv("TEST_CHAT_PDF_OUT"); target != "" {
		if err := os.WriteFile(target, []byte(content), 0600); err != nil {
			t.Fatal(err)
		}
	}
	submit(M{"name": "../foo.txt", "text": "YQ=="}, 400, true)
	submit(M{"name": "file.apk", "text": "YQ=="}, 400, true)
	submit(M{"name": "empty.txt", "text": "AA=="}, 400, true)
	submit(M{"name": "bad.pdf", "pages": []string{"YWJj"}}, 400, true)
	next := copyMap(a.db)
	delete(next, "conversations")
	a.save(next)
	if _, err := os.Stat(a.mediaPath("doc-" + key)); !os.IsNotExist(err) {
		t.Fatal("orphaned document")
	}
}

func TestChatCoordinates(t *testing.T) {
	a, u, peer := guardFixture(t)
	point := M{"lat": 55.75581, "lon": 37.61761, "accuracy": 10.0}
	send := func(pt M, code int) {
		chatTestCall(t, a, "POST", "/api/chat/send", u, false, M{"peer": peer["id"], "text": "Геопозиция", "id": id(), "location": pt}, code)
	}
	send(point, 201)
	got := chatTestCall(t, a, "GET", "/api/chat?peer="+str(u["id"]), peer, false, nil, 200)
	if !strings.Contains(got, "55.75581") || !strings.Contains(got, "37.61761") {
		t.Fatal("missing point")
	}
	chatTestCall(t, a, "POST", "/api/chat/send", peer, false, M{"peer": u["id"], "text": "Встреча", "location": point}, 201)
	for _, bad := range []M{{"lat": 91.0, "lon": 1.0, "accuracy": 5.0}, {"lat": "a", "lon": 12.0, "accuracy": 1.0}, {"lat": 55.0, "lon": 37.0, "accuracy": 0.0}, {"lat": 55.0, "lon": 37.0, "accuracy": 1.0, "url": "bad"}} {
		send(bad, 400)
	}
	chatTestCall(t, a, "POST", "/api/chat/send", u, false, M{"peer": peer["id"], "text": "x", "location": point, "imageWebp": "a"}, 400)
	chatTestCall(t, a, "POST", "/api/support", u, false, M{"text": "x", "location": point}, 400)
}

func TestChatPlainTextSafety(t *testing.T) {
	a, u, peer := guardFixture(t)
	caption := "Тренировка <пример> & текст, 🏃‍♀️"
	chatTestCall(t, a, "POST", "/api/chat/send", u, false, M{"peer": peer["id"], "text": caption}, 201)
	raw := chatTestCall(t, a, "GET", "/api/chat?peer="+str(u["id"]), peer, false, nil, 200)
	if strings.Contains(raw, "<пример>") || !strings.Contains(raw, `\u003cпример\u003e`) {
		t.Fatal("unescaped HTML characters in json")
	}
	for _, bad := range []string{"test\u202etext", "bad\x00data", "a" + strings.Repeat("\u0301", 30)} {
		if safeChatText(bad) {
			t.Fatal("unsafe control accepted")
		}
		chatTestCall(t, a, "POST", "/api/chat/send", u, false, M{"peer": peer["id"], "text": bad}, 400)
	}
	if len(rows(a.chatWith(u, peer)["messages"])) != 1 {
		t.Fatal("invalid text stored")
	}
}
