package main

import (
	"bufio"
	"bytes"
	"context"
	"crypto/ecdh"
	"crypto/rand"
	"encoding/base64"
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"
)

func chatTestCall(t *testing.T, a *App, method, path string, user M, admin bool, input M, expected int) string {
	t.Helper()
	response := httptest.NewRecorder()
	request := httptest.NewRequest(method, path, nil)
	request.Header.Set("Origin", "https://svtp.example")
	c := &Request{Request: request, W: response, Path: request.URL.Path, Origin: "https://svtp.example", User: user, Admin: admin, Coach: str(user["role"]) == "coach", Input: input}
	func() {
		defer func() {
			if result := recover(); result != nil {
				failure, ok := result.(apiError)
				if !ok {
					t.Fatalf("%s panicked: %v", path, result)
				}
				c.json(M{"error": failure.text}, failure.status)
			}
		}()
		if !a.handleChat(c) {
			t.Fatalf("no matching chat route: %s", path)
		}
		c.streamAttachment()
	}()
	if response.Code != expected {
		t.Fatalf("%s status %d, want %d: %s", path, response.Code, expected, response.Body)
	}
	return response.Body.String()
}

func TestChatSupportUsesParticipantOwnedConversations(t *testing.T) {
	athlete := M{"id": id(), "role": "athlete", "name": "Спортсмен", "lineId": "athlete-profile"}
	coach := M{"id": id(), "role": "coach", "name": "Тренер", "lineId": "coach-profile", "review": M{"status": "approved"}}
	coach["coach"] = M{"firstName": "Имя", "lastName": "Фамилия", "sport": "Бег", "specialty": "Бег", "skills": "Спринт", "workHistory": "Тренер", "years": 3}
	coach["photo"] = "fixture"
	completeMarketplaceFixture(coach)
	outsider := M{"id": id(), "role": "athlete", "name": "Другой", "lineId": "other-profile"}
	a := &App{db: M{"users": []M{athlete, coach, outsider}}, stateFile: filepath.Join(t.TempDir(), "state.json")}
	coachID, athleteID := str(coach["id"]), str(athlete["id"])
	const message = "Готов к тренировке"
	messageID := id()
	input := M{"peer": coachID, "id": messageID, "text": message}

	chatTestCall(t, a, "POST", "/api/chat/send", athlete, false, input, 201)
	chatTestCall(t, a, "POST", "/api/chat/send", athlete, false, input, 200)
	if got := rows(a.chatWith(athlete, coach)["messages"]); len(got) != 1 {
		t.Fatalf("duplicate message persisted: %v", got)
	}
	if got := chatTestCall(t, a, "GET", "/api/chats", coach, false, nil, 200); !strings.Contains(got, `"unread":1`) {
		t.Fatalf("coach unread count incorrect: %s", got)
	}
	chatTestCall(t, a, "GET", "/api/chat?peer="+athleteID, outsider, false, nil, 404)
	chatTestCall(t, a, "POST", "/api/chat/read", coach, false, M{"peer": athleteID, "through": messageID}, 200)
	if got := chatTestCall(t, a, "GET", "/api/chats", coach, false, nil, 200); !strings.Contains(got, `"unread":0`) {
		t.Fatalf("coach read count incorrect: %s", got)
	}
	chatTestCall(t, a, "POST", "/api/support", outsider, false, M{"peerId": coachID, "text": "Не мой диалог"}, 404)
	chatTestCall(t, a, "POST", "/api/support", athlete, false, M{"peerId": coachID, "text": "Нужна помощь"}, 201)
	tickets := rows(a.db["supportTickets"])
	ticketID := str(tickets[0]["id"])
	ticketPath := "/api/moderation/conversation?ticket=" + ticketID
	chatTestCall(t, a, "GET", ticketPath, athlete, false, nil, 403)
	if tickets[0]["subjectId"] != coachID || tickets[0]["peerId"] != nil {
		t.Fatal("report must save the user ID without attaching a conversation")
	}
	chatTestCall(t, a, "GET", ticketPath, nil, true, nil, 404)
	chatTestCall(t, a, "POST", "/api/moderation/respond", nil, true, M{"id": ticketID, "text": "Мы помогли"}, 200)
	chatTestCall(t, a, "GET", ticketPath, nil, true, nil, 404)
	if got := chatTestCall(t, a, "GET", "/api/support", athlete, false, nil, 200); !strings.Contains(got, "Мы помогли") {
		t.Fatalf("support reply was not delivered: %s", got)
	}
}

func TestAdminCanJoinExistingChatAndSendAsSupport(t *testing.T) {
	athlete := M{"id": id(), "role": "athlete", "name": "Спортсмен", "lineId": "athlete-profile"}
	coach := M{"id": id(), "role": "coach", "name": "Тренер", "lineId": "coach-profile", "review": M{"status": "approved"}, "coach": M{"place": "Динамо"}}
	completeMarketplaceFixture(coach)
	a := &App{db: M{"users": []M{athlete, coach}, "conversations": []M{{"athleteId": athlete["id"], "coachId": coach["id"], "messages": []M{{"id": id(), "sender": athlete["id"], "text": "Здравствуйте", "time": nowMS()}}}}}, stateFile: filepath.Join(t.TempDir(), "state.json")}
	chatTestCall(t, a, "GET", "/api/moderation/conversation?peer="+str(coach["id"])+"&athlete="+str(athlete["id"]), nil, false, nil, 403)
	chatTestCall(t, a, "GET", "/api/moderation/conversation?peer="+str(coach["id"])+"&athlete="+str(athlete["id"]), nil, true, nil, 200)
	payload := M{"peer": coach["id"], "athlete": athlete["id"], "text": "Нужна помощь?", "id": id()}
	chatTestCall(t, a, "POST", "/api/moderation/chat/send", nil, true, payload, 201)
	chatTestCall(t, a, "POST", "/api/moderation/chat/send", nil, true, payload, 200)
	msgs := rows(a.chatWith(athlete, coach)["messages"])
	if len(msgs) != 2 {
		t.Fatalf("admin message duplicated on retry: %#v", msgs)
	}
	last := msgs[len(msgs)-1]
	if last["sender"] != "admin" || last["senderName"] != "Поддержка" || last["text"] != "Нужна помощь?" {
		t.Fatalf("admin message identity/text incorrect: %#v", last)
	}
}

func TestWebPushKeepsExistingVAPIDKeysAndRejectsOwnershipChanges(t *testing.T) {
	athlete := M{"id": id(), "role": "athlete", "lineId": "athlete-profile"}
	other := M{"id": id(), "role": "athlete", "lineId": "other-profile"}
	path := filepath.Join(t.TempDir(), "state.json")
	a := &App{db: M{"users": []M{athlete, other}}, stateFile: path}
	key := a.pushPublicKey()
	if got := (&App{stateFile: path}).pushPublicKey(); got != key || key == "" {
		t.Fatalf("public key changed on reload: %q, want %q", got, key)
	}
	info, err := os.Stat(path + ".vapid")
	if err != nil || info.Mode().Perm() != 0600 {
		t.Fatalf("key file is not private: %v", err)
	}
	browserKey, err := ecdh.P256().GenerateKey(rand.Reader)
	if err != nil {
		t.Fatal(err)
	}
	encode := base64.RawURLEncoding.EncodeToString
	subscription := M{
		"endpoint": "https://fcm.googleapis.com/fcm/send/browser",
		"keys":     M{"p256dh": encode(browserKey.PublicKey().Bytes()), "auth": encode(make([]byte, 16))},
	}
	chatTestCall(t, a, "POST", "/api/push/subscribe", athlete, false, M{"subscription": subscription}, 200)
	changed := copyMap(subscription)
	changed["keys"] = M{"p256dh": obj(subscription["keys"])["p256dh"], "auth": encode(append([]byte{1}, make([]byte, 15)...))}
	chatTestCall(t, a, "POST", "/api/push/subscribe", other, false, M{"subscription": changed}, 409)
	chatTestCall(t, a, "POST", "/api/push/unsubscribe", other, false, M{"endpoint": subscription["endpoint"]}, 200)
	if len(rows(a.db["pushSubscriptions"])) != 1 {
		t.Fatal("another user removed the subscription")
	}
	chatTestCall(t, a, "POST", "/api/push/unsubscribe", athlete, false, M{"endpoint": subscription["endpoint"]}, 200)
	if len(rows(a.db["pushSubscriptions"])) != 0 {
		t.Fatal("owner could not remove the subscription")
	}
}

func TestChatEventsSignalAndReleaseStream(t *testing.T) {
	user := M{"id": id(), "role": "athlete", "lineId": "athlete-profile"}
	token := id()
	a := &App{sessions: map[string]M{token: {"expires": nowMS() + 60000}}}
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		a.chatEvents(&Request{Request: r, W: w, User: user, Token: token})
	}))
	defer server.Close()
	ctx, cancel := context.WithTimeout(context.Background(), 3*time.Second)
	defer cancel()
	request, err := http.NewRequestWithContext(ctx, http.MethodGet, server.URL, nil)
	if err != nil {
		t.Fatal(err)
	}
	response, err := http.DefaultClient.Do(request)
	if err != nil {
		t.Fatal(err)
	}
	defer response.Body.Close()
	reader := bufio.NewReader(response.Body)
	read := func() error {
		line, err := reader.ReadString('\n')
		if err != nil || line != "event: chat\n" {
			return fmt.Errorf("read event: %q, %v", line, err)
		}
		payload, err := reader.ReadString('\n')
		if err != nil || !json.Valid([]byte(strings.TrimPrefix(payload, "data: "))) {
			return fmt.Errorf("read data: %q, %v", payload, err)
		}
		_, err = reader.ReadString('\n')
		return err
	}
	if err := read(); err != nil {
		t.Fatal(err)
	}
	a.signalChat(str(user["id"]))
	if err := read(); err != nil {
		t.Fatal(err)
	}
	cancel()
	for deadline := time.Now().Add(time.Second); ; {
		a.chat.eventsMu.Lock()
		n := a.chat.total
		a.chat.eventsMu.Unlock()
		if n == 0 {
			break
		}
		if time.Now().After(deadline) {
			t.Fatal("cancelled stream was not released")
		}
		time.Sleep(time.Millisecond)
	}
}

type chatTestTransport func(*http.Request) (*http.Response, error)

func (transport chatTestTransport) RoundTrip(request *http.Request) (*http.Response, error) {
	return transport(request)
}

func TestWebPushBuildsEncryptedRequestAndRemovesExpiredSubscription(t *testing.T) {
	device, err := ecdh.P256().GenerateKey(rand.Reader)
	if err != nil {
		t.Fatal(err)
	}
	userID := id()
	subscription := M{
		"endpoint": "https://fcm.googleapis.com/fcm/send/expired",
		"keys": M{
			"p256dh": base64.RawURLEncoding.EncodeToString(device.PublicKey().Bytes()),
			"auth":   base64.RawURLEncoding.EncodeToString(make([]byte, 16)),
		},
	}
	a := &App{
		db: M{
			"users":             []M{{"id": userID, "role": "coach"}},
			"pushSubscriptions": []M{{"userId": userID, "subscription": subscription}},
		},
		stateFile: filepath.Join(t.TempDir(), "state.json"),
	}
	sent := make(chan error, 1)
	const message = "Конфиденциальное сообщение"
	a.chat.pushSlots = make(chan struct{}, 1)
	a.chat.client = &http.Client{Transport: chatTestTransport(func(request *http.Request) (*http.Response, error) {
		body, err := io.ReadAll(request.Body)
		if err == nil && (request.Header.Get("Content-Encoding") != "aes128gcm" ||
			!strings.HasPrefix(request.Header.Get("Authorization"), "vapid ") ||
			bytes.Contains(body, []byte(message))) {
			err = fmt.Errorf("push did not encrypt the notification or authenticate the request")
		}
		sent <- err
		return &http.Response{StatusCode: 410, Body: io.NopCloser(strings.NewReader("")), Header: make(http.Header)}, nil
	})}
	a.mu.Lock()
	a.notifyPush(userID, message, "chat/support")
	a.mu.Unlock()
	select {
	case err := <-sent:
		if err != nil {
			t.Fatal(err)
		}
	case <-time.After(3 * time.Second):
		t.Fatal("notification was not dispatched")
	}
	for deadline := time.Now().Add(time.Second); ; {
		a.mu.Lock()
		n := len(rows(a.db["pushSubscriptions"]))
		a.mu.Unlock()
		if n == 0 {
			break
		}
		if time.Now().After(deadline) {
			t.Fatal("expired subscription was not removed")
		}
		time.Sleep(time.Millisecond)
	}
}
