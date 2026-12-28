package main

import (
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"net/url"
	"os"
	"path/filepath"
	"testing"
)

func TestAdminDeletionRemovesOnlyRelatedChatFiles(t *testing.T) {
	t.Setenv("SVOY_MODERATION_SECRET", "test-only-secret-at-least-32-characters")
	auth := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		var body M
		if r.URL.Path != "/internal/moderation/account" || json.NewDecoder(r.Body).Decode(&body) != nil ||
			body["action"] != "delete" || body["id"] != "target-identity" {
			w.WriteHeader(http.StatusBadRequest)
			return
		}
		w.Write([]byte(`{"ok":true}`))
	}))
	defer auth.Close()
	upstream, err := url.Parse(auth.URL)
	if err != nil {
		t.Fatal(err)
	}
	dir := t.TempDir()
	target := M{"id": "removed-coach", "lineId": "target-identity", "role": "coach"}
	unrelated := M{"athleteId": "athlete", "coachId": "other-coach", "messages": []M{{"text": "keep"}}}
	removed := M{"athleteId": "athlete", "coachId": "removed-coach", "messages": []M{{"text": "delete"}}}
	a := &App{
		db:        M{"users": []M{target}, "conversations": []M{unrelated, removed}},
		stateFile: filepath.Join(dir, "state.json"), chatFilesDir: filepath.Join(dir, "chats"),
		upstream: upstream, httpClient: auth.Client(),
	}
	if err := a.syncSavedChats(nil); err != nil {
		t.Fatal(err)
	}
	if entries, err := os.ReadDir(a.chatFilesDir); err != nil || len(entries) != 2 {
		t.Fatalf("expected two chat files: %v, %v", entries, err)
	}

	chatTestCall(t, a, http.MethodPost, "/api/moderation/manage-account", nil, true,
		M{"id": target["id"], "action": "delete", "confirm": "УДАЛИТЬ"}, http.StatusOK)
	if a.userByID(str(target["id"])) != nil || len(rows(a.db["conversations"])) != 1 {
		t.Fatal("account or chat remained in authoritative state")
	}
	entries, err := os.ReadDir(a.chatFilesDir)
	if err != nil || len(entries) != 1 {
		t.Fatalf("expected only the unrelated file: %v, %v", entries, err)
	}
	content, err := os.ReadFile(filepath.Join(a.chatFilesDir, entries[0].Name()))
	if err != nil || !json.Valid(content) {
		t.Fatalf("unrelated chat is missing or invalid: %v", err)
	}
	var saved M
	if err := json.Unmarshal(content, &saved); err != nil || saved["coachId"] != unrelated["coachId"] {
		t.Fatalf("kept wrong chat: %v", err)
	}
}
