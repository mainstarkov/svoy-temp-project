package main

import (
	"bytes"
	"context"
	"encoding/json"
	"log"
	"net/http"
	"os"
	"regexp"
	"slices"
	"strconv"
	"strings"
	"sync"
	"time"

	"golang.org/x/oauth2"
	"golang.org/x/oauth2/google"
)

var androidTokenPattern = regexp.MustCompile(`^[A-Za-z0-9_:\-]{30,512}$`)
var androidPushInit sync.Once
var androidPushClient *http.Client
var androidPushURL string
var androidPushSlots = make(chan struct{}, 32)

func (a *App) registerAndroidPush(c *Request) {
	userID := str(c.User["id"])
	token := str(c.Input["token"])
	if c.Header.Get("Origin") != c.Origin || userID != str(c.Input["recipient"]) {
		fail(403, "Войдите в свой аккаунт")
	}
	if !androidTokenPattern.MatchString(token) {
		fail(400, "Недействительный токен уведомлений")
	}
	if androidClient() == nil {
		fail(503, "Мобильные уведомления пока недоступны")
	}
	items := rows(a.db["androidPushTokens"])
	for _, item := range items {
		if str(item["token"]) == token && str(item["userId"]) == userID {
			c.json(M{}, 200)
			return
		}
	}
	updated := make([]M, 0, len(items)+1)
	count := 0
	for _, item := range slices.Backward(items) {
		if str(item["token"]) == token {
			continue
		}
		if str(item["userId"]) == userID {
			count++
			if count >= 12 {
				continue
			}
		}
		updated = append(updated, item)
	}
	slices.Reverse(updated)
	next := copyMap(a.db)
	next["androidPushTokens"] = append(updated, M{"token": token, "userId": userID})
	a.save(next)
	c.json(M{}, 200)
}

func (a *App) removeAndroidPush(userID, token string) {
	items := rows(a.db["androidPushTokens"])
	updated := slices.DeleteFunc(slices.Clone(items), func(item M) bool {
		return str(item["userId"]) == userID && str(item["token"]) == token
	})
	if len(updated) != len(items) {
		next := copyMap(a.db)
		next["androidPushTokens"] = updated
		a.save(next)
	}
}

func androidClient() *http.Client {
	androidPushInit.Do(func() {
		file := os.Getenv("SVTP_FIREBASE_CREDENTIALS")
		if file == "" {
			return
		}
		data, err := os.ReadFile(file)
		if err != nil {
			log.Print("cannot read Android push credentials")
			return
		}
		client := &http.Client{Timeout: 8 * time.Second}
		ctx := context.WithValue(context.Background(), oauth2.HTTPClient, client)
		creds, err := google.CredentialsFromJSON(ctx, data, "https://www.googleapis.com/auth/firebase.messaging")
		if err != nil || creds.ProjectID == "" {
			log.Print("invalid Android push credentials")
			return
		}
		androidPushClient = oauth2.NewClient(ctx, creds.TokenSource)
		androidPushClient.Timeout = 8 * time.Second
		androidPushURL = "https://fcm.googleapis.com/v1/projects/" + creds.ProjectID + "/messages:send"
	})
	return androidPushClient
}

func (a *App) notifyAndroid(userID, section string) {
	if section != "chats" && !strings.HasPrefix(section, "chat/") {
		return
	}
	client := androidClient()
	if client == nil {
		return
	}
	unread := 0
	for _, conversation := range rows(a.db["conversations"]) {
		if chatOther(conversation, userID) != "" {
			unread += chatUnread(rows(conversation["messages"]), userID)
		}
	}
	for _, item := range rows(a.db["androidPushTokens"]) {
		if str(item["userId"]) == userID {
			token := str(item["token"])
			select {
			case androidPushSlots <- struct{}{}:
				go a.sendAndroidPush(client, token, userID, unread)
			default:
				log.Print("Android push queue is full")
			}
		}
	}
}

func (a *App) sendAndroidPush(client *http.Client, token, userID string, unread int) {
	defer func() { <-androidPushSlots }()
	payload, err := json.Marshal(M{"message": M{
		"token":   token,
		"data":    M{"recipient": userID, "unread": strconv.Itoa(unread)},
		"android": M{"priority": "high", "ttl": "300s"},
	}})
	if err != nil {
		return
	}
	resp, err := client.Post(androidPushURL, "application/json", bytes.NewReader(payload))
	if err != nil {
		log.Print("Android push request failed")
		return
	}
	defer resp.Body.Close()
	if resp.StatusCode == http.StatusOK {
		return
	}
	var result struct {
		Error struct {
			Details []struct{ ErrorCode string }
		}
	}
	if err := json.NewDecoder(resp.Body).Decode(&result); err == nil {
		for _, detail := range result.Error.Details {
			if detail.ErrorCode == "UNREGISTERED" {
				a.mu.Lock()
				defer a.mu.Unlock()
				a.removeAndroidPush(userID, token)
				return
			}
		}
	}
	log.Printf("Android push rejected: HTTP %d", resp.StatusCode)
}
