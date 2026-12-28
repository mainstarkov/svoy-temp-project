package main

import (
	"bytes"
	"encoding/json"
	"io"
	"net/http"
	"net/url"
	"os"
	"slices"
	"time"
)

func (a *App) sendAccountModeration(c *Request, payload M, client *http.Client) M {
	secret := os.Getenv("SVOY_MODERATION_SECRET")
	if len(secret) < 32 || a.upstream == nil {
		fail(503, "Управление аккаунтами пока не настроено на сервере")
	}
	body, err := json.Marshal(payload)
	if err != nil {
		panic(err)
	}
	endpoint := a.upstream.ResolveReference(&url.URL{Path: "/internal/moderation/account"})
	request, err := http.NewRequestWithContext(c.Context(), http.MethodPost, endpoint.String(), bytes.NewReader(body))
	if err != nil {
		fail(502, "Не удалось связаться с сервисом аккаунтов")
	}
	request.Header.Set("Authorization", "Bearer "+secret)
	request.Header.Set("Content-Type", "application/json")
	request.Header.Set("X-Svoy-Client-IP", clientIP(c.Request))
	request.Header.Set("X-Aspart-House", "athlete-new")
	response, err := client.Do(request)
	if err != nil {
		fail(502, "Сервис аккаунтов временно недоступен")
	}
	defer response.Body.Close()
	var result M
	if json.NewDecoder(io.LimitReader(response.Body, 65536)).Decode(&result) != nil {
		fail(502, "Сервис аккаунтов вернул некорректный ответ")
	}
	if response.StatusCode >= 400 && response.StatusCode < 500 && str(result["error"]) != "" {
		fail(response.StatusCode, str(result["error"]))
	}
	if response.StatusCode >= 400 {
		fail(502, "Не удалось выполнить действие в сервисе аккаунтов")
	}
	return result
}

// The site lock must be held while checking the target and revoking site sessions.
func (a *App) manageAccount(c *Request) {
	var identity string
	if truth(c.Input["accountOnly"]) {
		identity = str(c.Input["id"])
		// The list can be stale. Never bypass profile-level protection or
		// deletion cleanup if the account acquired a profile in the meantime.
		if identity != "" && len(a.profiles(identity)) != 0 {
			fail(409, "У аккаунта уже есть анкета. Откройте её для управления")
		}
	} else {
		target := a.userByID(str(c.Input["id"]))
		identity = str(target["lineId"])
	}
	if identity == "" {
		fail(404, "Аккаунт не найден")
	}
	profiles := a.profiles(identity)
	if identity == str(c.Access["lineId"]) || a.admins[identity] || slices.ContainsFunc(profiles, func(profile M) bool {
		return a.admins[str(profile["id"])]
	}) {
		fail(403, "Этот аккаунт нельзя изменять через модерацию")
	}
	action := str(c.Input["action"])
	if action != "email" && action != "delete" {
		fail(400, "Неизвестное действие")
	}
	if action == "delete" && str(c.Input["confirm"]) != "УДАЛИТЬ" {
		fail(400, "Подтвердите удаление аккаунта")
	}
	client := *a.httpClient
	client.CheckRedirect = func(*http.Request, []*http.Request) error { return http.ErrUseLastResponse }
	a.sendAccountModeration(c, M{"action": action, "id": identity, "email": c.Input["email"], "requireExisting": truth(c.Input["accountOnly"])}, &client)
	if action == "delete" {
		drafts := copyMap(obj(a.db["coachDrafts"]))
		removed := make(map[string]bool, len(profiles))
		for _, profile := range profiles {
			profileID := str(profile["id"])
			removed[profileID] = true
			delete(drafts, profileID)
		}
		next := copyMap(a.db)
		next["users"] = slices.DeleteFunc(slices.Clone(rows(a.db["users"])), func(profile M) bool {
			return str(profile["lineId"]) == identity
		})
		affected := make(map[string]bool)
		next["conversations"] = slices.DeleteFunc(slices.Clone(rows(a.db["conversations"])), func(chat M) bool {
			athlete, coach := str(chat["athleteId"]), str(chat["coachId"])
			if !removed[athlete] && !removed[coach] {
				return false
			}
			affected[athlete], affected[coach] = true, true
			return true
		})
		next["chatBlocks"] = slices.DeleteFunc(slices.Clone(rows(a.db["chatBlocks"])), func(block M) bool {
			return removed[str(block["userId"])] || removed[str(block["peerId"])]
		})
		for _, key := range []string{"supportTickets", "notifications", "androidPushTokens"} {
			next[key] = slices.DeleteFunc(slices.Clone(rows(a.db[key])), func(item M) bool {
				return removed[str(item["userId"])]
			})
		}
		next["coachDrafts"] = drafts
		deleted := copyMap(obj(a.db["deletedAccounts"]))
		deleted[identity] = true
		privacy := copyMap(obj(a.db["privacy"]))
		delete(privacy, identity)
		next["privacy"] = privacy
		next["deletedAccounts"] = deleted
		next["trainingRequests"] = slices.DeleteFunc(slices.Clone(rows(a.db["trainingRequests"])), func(request M) bool {
			return removed[str(request["athleteId"])] && request["status"] == "open"
		})
		next["pushSubscriptions"] = slices.DeleteFunc(slices.Clone(rows(a.db["pushSubscriptions"])), func(subscription M) bool {
			return removed[str(subscription["userId"])]
		})
		bookings := slices.Clone(rows(a.db["bookings"]))
		now := time.Now()
		for i, booking := range bookings {
			athlete, coach := str(booking["athleteId"]), str(booking["coachId"])
			if (!removed[athlete] && !removed[coach]) || !bookingTime(booking["time"]).After(now) {
				continue
			}
			status := bookingStatus(booking, now)
			if status != "pending" && status != "confirmed" {
				continue
			}
			cancelled := copyMap(booking)
			cancelled["status"], cancelled["version"] = "cancelled", num(booking["version"])+1
			bookings[i] = cancelled
			recipient := athlete
			if removed[athlete] {
				recipient = coach
			}
			if !removed[recipient] && recipient != "" {
				appendChatNotice(next, recipient, "Тренировка отменена: аккаунт второго участника удалён.")
			}
		}
		next["bookings"] = bookings
		a.save(next)
		for participant := range affected {
			if !removed[participant] && participant != "" {
				a.signalChat(participant)
			}
		}
		for token, session := range a.sessions {
			if str(session["lineId"]) == identity {
				delete(a.sessions, token)
			}
		}
	}
	c.json(M{}, 200)
}
