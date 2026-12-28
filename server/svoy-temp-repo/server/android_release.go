package main

import (
	"bytes"
	"encoding/json"
	"log"
	"net/http"
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"time"
)

// Each edition publishes latest.json atomically after its APK. Push only a
// wake-up signal. The client obtains all release details from its own origin.
func announceRelease(root, edition string, previous int, send func(string, int) bool) int {
	dir := filepath.Join(root, edition)
	data, err := os.ReadFile(filepath.Join(dir, "latest.json"))
	var meta struct {
		Edition     string
		VersionCode int
		VersionName string
	}
	if err != nil || len(data) > 4096 || json.Unmarshal(data, &meta) != nil ||
		meta.Edition != edition || meta.VersionCode <= previous || meta.VersionName == "" {
		return previous
	}
	apk, err := os.Stat(filepath.Join(dir, edition+"-"+strconv.Itoa(meta.VersionCode)+".apk"))
	if err != nil || !apk.Mode().IsRegular() || apk.Size() == 0 {
		return previous
	}
	if send(edition, meta.VersionCode) {
		return meta.VersionCode
	}
	return previous
}

func sendRelease(client *http.Client, url, edition string, version int) bool {
	body, _ := json.Marshal(M{"message": M{
		"topic":   "svtp_updates_" + edition,
		"data":    M{"release": edition, "version": strconv.Itoa(version)},
		"android": M{"priority": "high", "ttl": "86400s", "collapse_key": "release_" + edition},
	}})
	response, err := client.Post(url, "application/json", bytes.NewReader(body))
	if err != nil {
		return false
	}
	defer response.Body.Close()
	return response.StatusCode == http.StatusOK
}

func watchAndroidReleases(stateFile string) {
	client := androidClient()
	if client == nil {
		return
	}
	root := env("SVTP_RELEASE_DIR", "/opt/svoy-temp/public/app-updates")
	for _, edition := range []string{"athlete", "coach"} {
		go func(edition string) {
			key := stateFile + "." + edition + ".announced"
			raw, _ := os.ReadFile(key)
			last, _ := strconv.Atoi(strings.TrimSpace(string(raw)))
			for {
				delay := 5 * time.Second
				next := announceRelease(root, edition, last, func(n string, v int) bool {
					if sendRelease(client, androidPushURL, n, v) {
						return true
					}
					log.Printf("Cannot announce %s version %d, retrying", n, v)
					delay = time.Minute
					return false
				})
				if next != last {
					last = next
					if os.WriteFile(key+".tmp", []byte(strconv.Itoa(last)), 0600) != nil || os.Rename(key+".tmp", key) != nil {
						log.Printf("Cannot save %s release notification state", edition)
					}
				}
				time.Sleep(delay)
			}
		}(edition)
	}
}
