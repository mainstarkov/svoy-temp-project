package main

import (
	"encoding/json"
	"fmt"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"
)

func guardFixture(t *testing.T) (*App, M, M) {
	t.Helper()
	one := M{"id": id(), "role": "athlete", "lineId": "person"}
	two := M{"id": id(), "role": "coach", "lineId": "coach", "review": M{"status": "approved"}, "photo": "fixture", "coach": M{"firstName": "Иван", "lastName": "Иванов", "sport": "Бокс", "specialty": "Бокс", "skills": "Техника", "workHistory": "Клуб", "years": 3}}
	completeMarketplaceFixture(two)
	return &App{db: M{"users": []M{one, two}}, stateFile: filepath.Join(t.TempDir(), "state.json")}, one, two
}

func TestChatCooldownAndRetries(t *testing.T) {
	a, u, peer := guardFixture(t)
	message := func(text string) M { return M{"peer": peer["id"], "id": id(), "text": text} }
	m := message("Привет")
	chatTestCall(t, a, "POST", "/api/chat/send", u, false, m, 201)
	for range 15 {
		chatTestCall(t, a, "POST", "/api/chat/send", u, false, m, 200)
	}
	for range 2 {
		chatTestCall(t, a, "POST", "/api/chat/send", u, false, message("Да"), 201)
	}
	chatTestCall(t, a, "POST", "/api/chat/send", u, false, message("Встречаемся завтра"), 429)
	if len(obj(a.db["chatRestrictions"])) != 0 {
		t.Fatal("normal burst suspended account")
	}
	for range 10 {
		chatTestCall(t, a, "POST", "/api/chat/send", u, false, message("Ещё"), 429)
	}
	if obj(obj(a.db["chatRestrictions"])["person"])["reason"] != "ignored_cooldown" {
		t.Fatal("missing flood sanction")
	}
	chatTestCall(t, a, "GET", "/api/chat?peer="+str(peer["id"]), u, false, nil, 200)
	chatTestCall(t, a, "POST", "/api/chat/send", peer, false, M{"peer": u["id"], "text": "Добрый день!"}, 201)
}

func TestChatRepeatAndRecovery(t *testing.T) {
	a, u, peer := guardFixture(t)
	for i, s := range []string{"Доброе утро 123", "ДОБРОЕ УТРО, 123!", "Доброе утро １２３", "Доброе\u200bутро 123"} {
		if i == 3 {
			a.chat.sendWindows["person"].recent[0].at = time.Now().Add(-6 * time.Second)
		}
		chatTestCall(t, a, "POST", "/api/chat/send", u, false, M{"peer": peer["id"], "id": id(), "text": s}, []int{201, 201, 201, 429}[i])
	}
	if len(rows(a.chatWith(u, peer)["messages"])) != 3 {
		t.Fatal("repeat saved")
	}
	raw, err := os.ReadFile(a.stateFile)
	if err != nil {
		t.Fatal(err)
	}
	restored := &App{stateFile: a.stateFile}
	if err = json.Unmarshal(raw, &restored.db); err != nil {
		t.Fatal(err)
	}
	alt := M{"id": id(), "role": "coach", "lineId": "person"}
	support := M{"text": "Нужна помощь"}
	if got := chatTestCall(t, restored, "POST", "/api/support", alt, false, support, 429); !strings.Contains(got, "10 мин.") {
		t.Fatal(got)
	}
	for i, d := range []time.Duration{time.Hour, 24 * time.Hour, 24 * time.Hour} {
		obj(obj(restored.db["chatRestrictions"])["person"])["until"] = nowMS() - 1
		for j := 0; j < 5; j++ {
			status := 400
			if j == 4 {
				status = 429
			}
			chatTestCall(t, restored, "POST", "/api/support", alt, false, M{"text": "Test", "photoId": id()}, status)
		}
		entry := obj(obj(restored.db["chatRestrictions"])["person"])
		delta := int64(num(entry["until"])) - nowMS()
		if delta < d.Milliseconds()-5000 || delta > d.Milliseconds() {
			t.Fatalf("step %d: unexpected interval %d", i, delta)
		}
	}
	obj(obj(restored.db["chatRestrictions"])["person"])["until"] = nowMS() - 1
	chatTestCall(t, restored, "POST", "/api/support", alt, false, support, 201)
}

func TestChatRepeatedInvalidAttachments(t *testing.T) {
	a, u, peer := guardFixture(t)
	for i := 0; i < 5; i++ {
		if i >= 3 {
			a.chat.sendWindows["person"].recent[i-3].at = time.Now().Add(-6 * time.Second)
		}
		status := 400
		if i == 4 {
			status = 429
		}
		chatTestCall(t, a, "POST", "/api/chat/send", u, false, M{"id": id(), "text": fmt.Sprint(i), "peer": peer["id"], "imageWebp": "YWJj"}, status)
	}
	if len(rows(a.db["conversations"])) != 0 || obj(obj(a.db["chatRestrictions"])["person"])["reason"] != "invalid_payload" {
		t.Fatal("bad attachment was not blocked")
	}
}

func TestChatPhotoRepeatAcrossCaptions(t *testing.T) {
	a, u, peer := guardFixture(t)
	const encoded = "UklGRkAAAABXRUJQVlA4IDQAAADwAQCdASoMAAwAAUAgJaACdLoB+AAEyAAA/vEpL/5T98wA+YAf8p+/+wd/Qd/Qd/pwAAAA"
	for i := 0; i < 4; i++ {
		status := 201
		if i == 3 {
			a.chat.sendWindows["person"].recent[0].at = time.Now().Add(-6 * time.Second)
			status = 429
		}
		chatTestCall(t, a, "POST", "/api/chat/send", u, false, M{"peer": peer["id"], "id": id(), "text": fmt.Sprint(i), "imageWebp": encoded}, status)
	}
	if len(rows(a.chatWith(u, peer)["messages"])) != 3 {
		t.Fatal("photo repeat saved")
	}
	files, err := os.ReadDir(filepath.Dir(a.mediaPath("sample")))
	if err != nil || len(files) != 3 {
		t.Fatal("orphaned media", err)
	}
}

func TestChatRepeatedBursts(t *testing.T) {
	a, u, peer := guardFixture(t)
	for burst := 0; burst < 3; burst++ {
		for i := 0; i < 4; i++ {
			code := 201
			if i == 3 {
				code = 429
			}
			chatTestCall(t, a, "POST", "/api/chat/send", u, false, M{"peer": peer["id"], "id": id(), "text": fmt.Sprint(burst, i)}, code)
		}
		if burst < 2 {
			w := a.chat.sendWindows["person"]
			w.cooldown = time.Now().Add(-time.Second)
			for i := range w.recent {
				w.recent[i].at = w.recent[i].at.Add(-7 * time.Second)
			}
		}
	}
	if obj(obj(a.db["chatRestrictions"])["person"])["reason"] != "flood" {
		t.Fatal("no suspension for bursts")
	}
}
