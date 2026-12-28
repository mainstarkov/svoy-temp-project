package main

import (
	"crypto/sha256"
	"encoding/hex"
	"math"
	"net/netip"
	"strings"
	"time"
)

const privacyVersion = "2026-12-21.1"
const historyWindow = 30 * 24 * time.Hour
const deviceDenied = "Доступ с этого устройства ограничен. Обратитесь в поддержку."

func deviceKey(c *Request) string {
	raw := c.Header.Get("X-Svoy-Device")
	if raw == "" {
		return ""
	}
	if b, e := hex.DecodeString(raw); e != nil || len(b) != 32 {
		fail(400, "Некорректный идентификатор устройства")
	}
	// The client token itself is never returned, even to administrators.
	sum := sha256.Sum256([]byte("svoy-device-v1:" + strings.ToLower(raw)))
	return hex.EncodeToString(sum[:])
}
func (a *App) checkDevice(c *Request) string {
	key := deviceKey(c)
	prior := str(c.Access["deviceKey"])
	bans := obj(a.db["deviceBans"])
	if bans[key] != nil || bans[prior] != nil {
		fail(403, deviceDenied)
	}
	if prior != "" && key != "" && key != prior {
		fail(403, "Войдите на этом устройстве заново")
	}
	return key
}
func recent(items any, limit int) []M {
	cutoff := nowMS() - historyWindow.Milliseconds()
	result := []M{}
	for _, r := range rows(items) {
		if num(r["at"]) >= float64(cutoff) && len(result) < limit {
			result = append(result, r)
		}
	}
	return result
}
func (a *App) savePrivacy(identity string, record M) {
	records := copyMap(obj(a.db["privacy"]))
	records[identity] = record
	next := copyMap(a.db)
	next["privacy"] = records
	a.save(next)
}

// Administrators can be configured by account ID or by a linked profile ID.
// Device bans apply across accounts, so a shared device must also be protected.
func (a *App) protectedAdminIdentity(identity string) bool {
	if a.admins[identity] {
		return true
	}
	for _, profile := range a.profiles(identity) {
		if a.admins[str(profile["id"])] {
			return true
		}
	}
	return false
}

func (a *App) protectedAdminDevice(key string) bool {
	for identity, value := range obj(a.db["privacy"]) {
		if !a.protectedAdminIdentity(identity) {
			continue
		}
		for _, device := range rows(obj(value)["devices"]) {
			if str(device["key"]) == key {
				return true
			}
		}
	}
	return false
}

func (a *App) privacyRoute(c *Request) bool {
	key := a.checkDevice(c)
	identity := str(c.Access["lineId"])
	if c.Path == "/api/moderation/device" && c.Method == "POST" {
		if !c.Admin || identity == "" {
			fail(403, "Только для администратора")
		}
		target := str(a.userByID(str(c.Input["userId"]))["lineId"])
		if target == "" || target == identity {
			fail(400, "Выберите другой аккаунт")
		}
		rec := obj(obj(a.db["privacy"])[target])
		bans := copyMap(obj(a.db["deviceBans"]))
		reason := trim(c.Input["reason"])
		ban, ok := c.Input["ban"].(bool)
		if !ok || utfLen(reason) < 4 || utfLen(reason) > 240 {
			fail(400, "Укажите причину решения")
		}
		if ban && a.protectedAdminIdentity(target) {
			fail(403, "Нельзя ограничить устройство администратора")
		}
		for _, d := range rows(rec["devices"]) {
			if d["id"] != c.Input["id"] || !truth(d["id"]) {
				continue
			}
			dk := str(d["key"])
			if dk == key || dk == "" {
				fail(400, "Проверьте устройство")
			}
			if ban && a.protectedAdminDevice(dk) {
				fail(403, "Устройство используется администратором")
			}
			if (bans[dk] != nil) == ban {
				fail(409, "Статус изменился. Обновите страницу.")
			}
			event := M{"actor": identity, "at": nowMS(), "reason": reason, "ban": ban, "id": d["id"]}
			if ban {
				bans[dk] = event
			} else {
				delete(bans, dk)
			}
			next := copyMap(a.db)
			next["deviceBans"] = bans
			next["deviceActions"] = append([]M{event}, recent(next["deviceActions"], 499)...)
			a.save(next)
			c.json(M{"blocked": ban}, 200)
			return true
		}
		fail(404, "Устройство не найдено")
	}
	if c.Path == "/api/privacy/places" && c.Method == "GET" {
		if identity == "" || key == "" || c.Access["deviceKey"] != key || c.User == nil {
			fail(403, "Войдите на этом устройстве")
		}
		rec := obj(obj(a.db["privacy"])[identity])
		c.json(M{"places": recent(rec["places"], 5)}, 200)
		return true
	}
	if c.Path != "/api/privacy" && c.Path != "/api/privacy/place" {
		return false
	}
	if c.Method != "POST" || identity == "" || c.User == nil || key == "" {
		fail(403, "Войдите в приложении")
	}
	rec := copyMap(obj(obj(a.db["privacy"])[identity]))
	if c.Path == "/api/privacy/place" {
		if rec["version"] != privacyVersion || c.Access["deviceKey"] != key {
			fail(403, "Сначала подтвердите условия")
		}
		if c.Input["clear"] == true {
			delete(rec, "places")
		} else {
			lat, ok := c.Input["lat"].(float64)
			lon, ok2 := c.Input["lon"].(float64)
			if !ok || !ok2 || lat < 54 || lat > 57 || lon < 35 || lon > 40 || c.Input["consent"] != true {
				fail(400, "Подтвердите сохранение точки")
			}
			rec["places"] = append([]M{{"lat": math.Round(1000*lat) / 1000, "lon": math.Round(1000*lon) / 1000, "at": nowMS(), "consent": privacyVersion}}, recent(rec["places"], 4)...)
		}
	} else {
		if c.Input["version"] != privacyVersion || c.Input["accept"] != true {
			fail(400, "Подтвердите политику конфиденциальности")
		}
		devices := []M{}
		entry := M{"id": id(), "key": key, "at": nowMS(), "role": c.role()}
		for _, d := range rows(rec["devices"]) {
			if d["key"] == key {
				entry["id"] = d["id"]
			} else if len(devices) < 9 {
				devices = append(devices, d)
			}
		}
		rec["devices"] = append([]M{entry}, devices...)
		if rec["version"] != privacyVersion {
			rec["version"] = privacyVersion
			rec["acceptedAt"] = nowMS()
		}
		if ip, err := netip.ParseAddr(clientIP(c.Request)); err == nil {
			ips := []M{{"at": nowMS(), "ip": ip.String(), "device": entry["id"]}}
			for _, prev := range recent(rec["addresses"], 10) {
				if prev["ip"] != ip.String() && len(ips) < 10 {
					ips = append(ips, prev)
				}
			}
			rec["addresses"] = ips
		}
		rec["places"] = recent(rec["places"], 5)
	}
	a.savePrivacy(identity, rec)
	if session := a.sessions[c.Token]; session != nil {
		session["deviceKey"] = key
	}
	c.json(M{"ok": true}, 200)
	return true
}
func (a *App) privacyDetails(identity string) M {
	rec := obj(obj(a.db["privacy"])[identity])
	devices := []M{}
	for _, d := range rows(rec["devices"]) {
		key := str(d["key"])
		ban := obj(obj(a.db["deviceBans"])[key])
		devices = append(devices, M{"id": d["id"], "role": d["role"], "at": d["at"], "blocked": ban != nil, "reason": ban["reason"]})
	}
	return M{"acceptedAt": rec["acceptedAt"], "version": rec["version"], "devices": devices, "addresses": recent(rec["addresses"], 10), "places": recent(rec["places"], 5)}
}

// Keep expired entries out of the next persisted snapshot, even for inactive accounts.
func purgePrivateHistory(next M) {
	records := obj(next["privacy"])
	var updated M
	for identity, value := range records {
		entry := obj(value)
		for field, limit := range map[string]int{"addresses": 10, "places": 5} {
			if len(rows(entry[field])) == 0 {
				continue
			}
			entries := recent(entry[field], limit)
			if len(entries) == len(rows(entry[field])) {
				continue
			}
			if updated == nil {
				updated = copyMap(records)
			}
			copy := copyMap(obj(updated[identity]))
			copy[field] = entries
			updated[identity] = copy
		}
	}
	if updated != nil {
		next["privacy"] = updated
	}
}
