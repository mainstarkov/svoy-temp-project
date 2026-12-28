package main

import (
	"crypto/sha256"
	"encoding/json"
	"fmt"
	"os"
	"path/filepath"
	"reflect"
	"regexp"
)

var chatFileName = regexp.MustCompile(`^[a-f0-9]{64}\.json$`)

func chatFileIndex(state M) map[string]M {
	files := make(map[string]M)
	for _, chat := range rows(state["conversations"]) {
		key := sha256.Sum256([]byte(str(chat["athleteId"]) + "\x00" + str(chat["coachId"])))
		files[fmt.Sprintf("%x.json", key)] = chat
	}
	return files
}

// SQLite remains the source of truth. At startup, reconcile files left by an interrupted update.
func syncChatFiles(dir string, before, after M) error {
	if err := os.MkdirAll(dir, 0700); err != nil {
		return err
	}
	current := chatFileIndex(after)
	prior := chatFileIndex(before)
	if before == nil {
		entries, err := os.ReadDir(dir)
		if err != nil {
			return err
		}
		for _, entry := range entries {
			if chatFileName.MatchString(entry.Name()) {
				prior[entry.Name()] = nil
			}
		}
	}
	for name := range prior {
		if current[name] == nil {
			if err := os.Remove(filepath.Join(dir, name)); err != nil && !os.IsNotExist(err) {
				return err
			}
		}
	}
	for name, chat := range current {
		if reflect.DeepEqual(chat, prior[name]) {
			continue
		}
		if err := writeChatFile(dir, name, chat); err != nil {
			return err
		}
	}
	return nil
}

func writeChatFile(dir, name string, chat M) error {
	file, err := os.CreateTemp(dir, ".chat-*")
	if err != nil {
		return err
	}
	defer os.Remove(file.Name())
	err = json.NewEncoder(file).Encode(chat)
	if closeErr := file.Close(); err == nil {
		err = closeErr
	}
	if err != nil {
		return err
	}
	return os.Rename(file.Name(), filepath.Join(dir, name))
}

func (a *App) syncSavedChats(before M) error {
	if a.chatFilesDir == "" {
		return nil
	}
	if a.chatFilesNeedSync {
		before = nil
	}
	err := syncChatFiles(a.chatFilesDir, before, a.db)
	a.chatFilesNeedSync = err != nil
	return err
}
