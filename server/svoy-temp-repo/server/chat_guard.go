package main

import (
	"crypto/sha256"
	"fmt"
	"strconv"
	"strings"
	"time"
	"unicode"

	"golang.org/x/text/unicode/norm"
)

// Chat and support share the authenticated identity across roles and devices.
// All accesses run under App.mu. Only active sanctions survive a restart.
type chatAttempt struct {
	at     time.Time
	digest [32]byte
	peer   string
}
type chatSendWindow struct {
	recent    []chatAttempt
	strikes   []time.Time
	malformed []time.Time
	cooldown  time.Time
	ignored   int
	last      time.Time
}

func (a *App) sendWindow(key string, now time.Time) *chatSendWindow {
	if a.chat.sendWindows == nil {
		a.chat.sendWindows = make(map[string]*chatSendWindow)
	}
	if now.Sub(a.chat.lastSendSweep) >= time.Minute {
		for k, w := range a.chat.sendWindows {
			if now.Sub(w.last) >= 2*time.Minute {
				delete(a.chat.sendWindows, k)
			}
		}
		a.chat.lastSendSweep = now
	}
	w := a.chat.sendWindows[key]
	if w == nil {
		w = &chatSendWindow{}
		a.chat.sendWindows[key] = w
	}
	w.last = now
	return w
}

func chatSlowDown(c *Request, remaining time.Duration) {
	seconds := int((remaining + time.Second - 1) / time.Second)
	c.W.Header().Set("Retry-After", strconv.Itoa(seconds))
	if seconds < 60 {
		fail(429, fmt.Sprintf("Попробуйте отправить через %d сек.", seconds))
	}
	if seconds >= 3600 {
		fail(429, fmt.Sprintf("Отправка временно ограничена. Повторите через %d ч.", (seconds+3599)/3600))
	}
	fail(429, fmt.Sprintf("Отправка временно ограничена. Повторите через %d мин.", (seconds+59)/60))
}

func (a *App) suspendChat(c *Request, key string, now time.Time, reason string) {
	bans := M{}
	for uid, entry := range obj(a.db["chatRestrictions"]) {
		if int64(num(obj(entry)["expires"])) > now.UnixMilli() {
			bans[uid] = entry
		}
	}
	level := min(3, 1+int(num(obj(bans[key])["level"])))
	length := []time.Duration{10 * time.Minute, time.Hour, 24 * time.Hour}[level-1]
	until := now.Add(length)
	bans[key] = M{"level": level, "until": until.UnixMilli(), "expires": until.Add(24 * time.Hour).UnixMilli(), "reason": reason}
	next := copyMap(a.db)
	next["chatRestrictions"] = bans
	a.save(next)
	delete(a.chat.sendWindows, key)
	chatSlowDown(c, length)
}

func (a *App) checkChatBan(c *Request, now time.Time) {
	key := str(c.User["lineId"])
	if key == "" || truth(c.User["banned"]) {
		fail(403, "Нельзя отправить сообщение")
	}
	ban := obj(obj(a.db["chatRestrictions"])[key])
	if until := int64(num(ban["until"])); until > now.UnixMilli() {
		chatSlowDown(c, time.UnixMilli(until).Sub(now))
	}
}

func recordIncident(events []time.Time, now time.Time) []time.Time {
	for len(events) > 0 && now.Sub(events[0]) >= 2*time.Minute {
		events = events[1:]
	}
	return append(events, now)
}

func (a *App) invalidChatUpload(c *Request, now time.Time) {
	key := str(c.User["lineId"])
	if key == "" {
		return
	}
	w := a.sendWindow(key, now)
	w.malformed = recordIncident(w.malformed, now)
	if len(w.malformed) >= 5 {
		a.suspendChat(c, key, now, "invalid_payload")
	}
}

// An idempotent retry of a delivered message returns before the rate checks.
func (a *App) limitChatSend(c *Request) {
	now := time.Now()
	key := str(c.User["lineId"])
	w := a.sendWindow(key, now)
	if now.Before(w.cooldown) {
		w.ignored++
		if w.ignored >= 10 {
			a.suspendChat(c, key, now, "ignored_cooldown")
		}
		chatSlowDown(c, w.cooldown.Sub(now))
	}
	for len(w.recent) > 0 && now.Sub(w.recent[0].at) >= time.Minute {
		w.recent = w.recent[1:]
	}
	n := len(w.recent)
	if n >= 3 && now.Sub(w.recent[n-3].at) < 5*time.Second {
		w.strikes = recordIncident(w.strikes, now)
		if len(w.strikes) >= 3 {
			a.suspendChat(c, key, now, "flood")
		}
		w.ignored = 0
		w.cooldown = now.Add(5 * time.Second)
		chatSlowDown(c, 5*time.Second)
	}
	peer := "support"
	if c.Path == "/api/chat/send" {
		peer = strings.Clone(str(c.Input["peer"]))
	}
	w.recent = append(w.recent, chatAttempt{at: now, peer: peer})
}

// Compare only canonical photo bytes or meaningful text, never filenames or
// the generic photo caption. Keep fingerprints in memory for one minute.
func (a *App) checkChatRepeat(c *Request, photo []byte) {
	if c.Path != "/api/chat/send" && c.Path != "/api/support" {
		return
	}
	key := str(c.User["lineId"])
	w := a.chat.sendWindows[key]
	if w == nil || len(w.recent) == 0 {
		return
	}
	last := len(w.recent) - 1
	current := &w.recent[last]
	if len(photo) > 0 {
		current.digest = sha256.Sum256(photo)
	} else {
		plain := strings.Map(func(r rune) rune {
			if unicode.IsLetter(r) || unicode.IsDigit(r) {
				return unicode.ToLower(r)
			}
			return -1
		}, norm.NFKC.String(str(c.Input["text"])))
		if len([]rune(plain)) < 10 {
			return
		}
		current.digest = sha256.Sum256([]byte(plain))
	}
	same, all := 1, 1
	for _, sent := range w.recent[:last] {
		if sent.digest != current.digest {
			continue
		}
		all++
		if sent.peer == current.peer {
			same++
		}
	}
	if same >= 4 || all >= 8 {
		a.suspendChat(c, key, current.at, "repeated_message")
	}
}
