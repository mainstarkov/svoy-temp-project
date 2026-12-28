package main

import (
	"encoding/base64"
	"os"
	"path/filepath"
	"strings"
	"testing"
)

func TestPrivateChatPhoto(t *testing.T) {
	athlete := M{"id": id(), "role": "athlete", "lineId": "a"}
	outsider := M{"id": id(), "role": "athlete", "lineId": "b"}
	coach := M{"id": id(), "role": "coach", "lineId": "c", "review": M{"status": "approved"}, "photo": "fixture", "coach": M{"firstName": "Иван", "lastName": "Иванов", "sport": "Бокс", "specialty": "Бокс", "skills": "Техника", "workHistory": "Клуб", "years": 3}}
	completeMarketplaceFixture(coach)
	a := &App{db: M{"users": []M{athlete, coach, outsider}}, stateFile: filepath.Join(t.TempDir(), "state.json")}
	encoded := "UklGRkAAAABXRUJQVlA4IDQAAADwAQCdASoMAAwAAUAgJaACdLoB+AAEyAAA/vEpL/5T98wA+YAf8p+/+wd/Qd/Qd/pwAAAA"
	if file := os.Getenv("TEST_CHAT_WEBP"); file != "" {
		b, e := os.ReadFile(file)
		if e != nil {
			t.Fatal(e)
		}
		encoded = base64.StdEncoding.EncodeToString(b)
	}
	input := M{"peer": coach["id"], "id": id(), "text": "Фото", "imageWebp": encoded}
	chatTestCall(t, a, "POST", "/api/chat/send", athlete, false, input, 201)
	chatTestCall(t, a, "POST", "/api/chat/send", athlete, false, input, 200)
	key := str(rows(a.chatWith(athlete, coach)["messages"])[0]["photoId"])
	url := "/api/chat/attachment?id=" + key
	for _, user := range []M{athlete, coach} {
		data := chatTestCall(t, a, "GET", url, user, false, nil, 200)
		if !strings.HasPrefix(data, "RIFF") || data[8:16] != "WEBPVP8 " {
			t.Fatal("not a clean webp")
		}
	}
	chatTestCall(t, a, "GET", url, outsider, false, nil, 404)
	chatTestCall(t, a, "GET", url, nil, false, nil, 404)
	chatTestCall(t, a, "POST", "/api/support", outsider, false, M{"text": "help", "imageWebp": encoded}, 201)
	ticket := rows(a.db["supportTickets"])[0]
	ticketURL := "/api/chat/attachment?id=" + str(ticket["photoId"])
	chatTestCall(t, a, "GET", ticketURL, athlete, false, nil, 404)
	chatTestCall(t, a, "GET", ticketURL, outsider, false, nil, 200)
	chatTestCall(t, a, "GET", ticketURL, nil, true, nil, 200)
	chatTestCall(t, a, "POST", "/api/chat/send", athlete, false, M{"peer": coach["id"], "text": "bad", "imageWebp": "YWJj"}, 400)
	chatTestCall(t, a, "POST", "/api/chat/send", athlete, false, M{"peer": coach["id"], "text": "big", "imageWebp": strings.Repeat("x", 1000000)}, 413)
	reply := M{"peer": athlete["id"], "id": id(), "text": "Ответ", "imageWebp": encoded}
	chatTestCall(t, a, "POST", "/api/chat/send", coach, false, reply, 201)
	messages := rows(a.chatWith(athlete, coach)["messages"])
	if len(messages) != 2 {
		t.Fatal("unexpected message count")
	}
	replyURL := "/api/chat/attachment?id=" + str(messages[1]["photoId"])
	chatTestCall(t, a, "GET", replyURL, athlete, false, nil, 200)
	chatTestCall(t, a, "GET", replyURL, outsider, false, nil, 404)
	next := copyMap(a.db)
	delete(next, "conversations")
	a.save(next)
	if _, err := os.Stat(a.mediaPath(key)); !os.IsNotExist(err) {
		t.Fatal("photo retained")
	}
}
