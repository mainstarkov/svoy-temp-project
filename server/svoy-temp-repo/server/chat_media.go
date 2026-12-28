package main

import (
	"bytes"
	"encoding/base64"
	"encoding/binary"
	"fmt"
	"io"
	"log"
	"os"
	"path/filepath"
	"strings"
	"time"

	"golang.org/x/image/webp"
)

const chatPhotoLimit = 700 << 10

// The client re-encodes a still photo. Reject containers with extra frames,
// metadata, trailing chunks or decompression dimensions beyond the app limit.
func checkedWebP(encoded string) []byte {
	if len(encoded) > base64.StdEncoding.EncodedLen(chatPhotoLimit) {
		fail(413, "Фотография слишком большая")
	}
	b, err := base64.StdEncoding.Strict().DecodeString(encoded)
	if err != nil || len(b) < 30 || len(b) > chatPhotoLimit || string(b[:4]) != "RIFF" || string(b[8:12]) != "WEBP" || int(binary.LittleEndian.Uint32(b[4:])) != len(b)-8 {
		fail(400, "Неверный формат фотографии")
	}
	// Android can wrap the lossy frame in VP8X with a colour profile.
	// Keep only the frame. Never persist EXIF, ICC or extra chunks.
	var frame []byte
	for rest := b[12:]; len(rest) > 0; {
		if len(rest) < 8 {
			fail(400, "Повреждённая фотография")
		}
		size := int64(binary.LittleEndian.Uint32(rest[4:]))
		end := 8 + size + (size & 1)
		if end > int64(len(rest)) {
			fail(400, "Повреждённая фотография")
		}
		switch string(rest[:4]) {
		case "VP8X":
			if size != 10 || rest[8] & ^byte(0x20) != 0 {
				fail(400, "Нужна статичная фотография")
			}
		case "ICCP":
		case "VP8 ":
			if frame != nil || size < 10 {
				fail(400, "Нужна одна фотография")
			}
			frame = rest[:end]
		default:
			fail(400, "Неверный формат фотографии")
		}
		rest = rest[end:]
	}
	if frame == nil {
		fail(400, "Нет изображения")
	}
	b = append(b[:12], frame...)
	binary.LittleEndian.PutUint32(b[4:8], uint32(len(b)-8))
	cfg, err := webp.DecodeConfig(bytes.NewReader(b))
	if err != nil || cfg.Width < 1 || cfg.Height < 1 || cfg.Width > 1600 || cfg.Height > 1600 {
		fail(400, "Неверный размер фотографии")
	}
	if _, err = webp.Decode(bytes.NewReader(b)); err != nil {
		fail(400, "Повреждённая фотография")
	}
	return b
}

func (a *App) mediaPath(key string) string {
	suffix := ".webp"
	if strings.HasPrefix(key, "doc-") {
		suffix = ".bin"
	}
	return filepath.Join(filepath.Dir(a.stateFile), "chat-images", key+suffix)
}

func (a *App) saveChatItem(next M, c *Request, item M) {
	if point := obj(c.Input["location"]); point != nil && c.Path == "/api/chat/send" {
		item["location"] = point
		a.checkChatRepeat(c, []byte(fmt.Sprintf("location:%.5f,%.5f", num(point["lat"]), num(point["lon"]))))
		a.save(next)
		return
	}
	encoded := str(c.Input["imageWebp"])
	if encoded == "" && c.document == nil {
		a.checkChatRepeat(c, nil)
		a.save(next)
		return
	}
	sender := str(item["sender"])
	if sender == "" {
		sender = str(item["userId"])
	}
	count := 0
	isDoc := c.document != nil
	tracks := func(m M) bool {
		if isDoc {
			return obj(m["file"]) != nil
		}
		return truth(m["photoId"])
	}
	cutoff := float64(nowMS() - 86400000)
	for _, dialog := range rows(a.db["conversations"]) {
		for _, m := range rows(dialog["messages"]) {
			if m["sender"] == sender && tracks(m) && num(m["time"]) >= cutoff {
				count++
			}
		}
	}
	for _, t := range rows(a.db["supportTickets"]) {
		if t["userId"] == sender && tracks(t) && num(t["time"]) >= cutoff {
			count++
		}
	}
	if isDoc && count >= 20 {
		fail(429, "За сутки можно отправить до 20 документов")
	}
	if count >= 100 {
		fail(429, "За сутки можно отправить до 100 фото")
	}
	b := func() []byte {
		if isDoc {
			return c.document.data
		}
		defer func() {
			if r := recover(); r != nil {
				if failure, ok := r.(apiError); ok && (failure.status == 400 || failure.status == 413) && c.Path != "/api/moderation/chat/send" {
					a.invalidChatUpload(c, time.Now())
				}
				panic(r)
			}
		}()
		return checkedWebP(encoded)
	}()
	a.checkChatRepeat(c, b)
	key := id()
	if isDoc {
		item["file"] = M{"id": key, "name": c.document.name, "size": len(b)}
		key = "doc-" + key
	} else {
		item["photoId"] = key
	}
	path := a.mediaPath(key)
	if err := os.MkdirAll(filepath.Dir(path), 0700); err != nil {
		fail(500, "Не удалось сохранить фото")
	}
	f, err := os.OpenFile(path, os.O_CREATE|os.O_EXCL|os.O_WRONLY, 0600)
	if err != nil {
		fail(500, "Не удалось сохранить фото")
	}
	saved := false
	defer func() {
		if !saved {
			os.Remove(path)
		}
	}()
	_, err = f.Write(b)
	if closeErr := f.Close(); err != nil || closeErr != nil {
		fail(500, "Не удалось сохранить фото")
	}
	a.save(next)
	saved = true
}

func (a *App) readAttachment(c *Request) {
	key := c.URL.Query().Get("id")
	uid := str(c.User["id"])
	if !chatID.MatchString(key) || (!c.Admin && (uid == "" || !truth(c.User["lineId"]) || truth(c.User["banned"]))) {
		fail(404, "Вложение недоступно")
	}
	allowed := false
	var file M
	match := func(item M) bool {
		if item["photoId"] == key {
			return true
		}
		if m := obj(item["file"]); m != nil && m["id"] == key {
			file = m
			return true
		}
		return false
	}
	for _, dialog := range rows(a.db["conversations"]) {
		if !c.Admin && (incompleteCoach(c.User) || chatOther(dialog, uid) == "") {
			continue
		}
		for _, m := range rows(dialog["messages"]) {
			if match(m) {
				allowed = true
				break
			}
		}
		if allowed {
			break
		}
	}
	if !allowed {
		for _, ticket := range rows(a.db["supportTickets"]) {
			if (c.Admin || ticket["userId"] == uid) && match(ticket) {
				allowed = true
				break
			}
		}
	}
	if !allowed {
		fail(404, "Вложение недоступно")
	}
	if file != nil {
		key = "doc-" + key
	}
	f, err := os.Open(a.mediaPath(key))
	if err != nil {
		fail(404, "Вложение недоступно")
	}
	if file != nil {
		mime := "text/plain; charset=utf-8"
		if strings.HasSuffix(str(file["name"]), ".pdf") {
			mime = "application/pdf"
			c.W.Header().Set("Content-Disposition", "attachment; filename=training.pdf")
		}

		c.W.Header().Set("Content-Type", mime)
	} else {
		c.W.Header().Set("Content-Type", "image/webp")
	}
	c.W.Header().Set("Content-Security-Policy", "default-src 'none'; sandbox; base-uri 'none'; frame-ancestors 'none'")
	c.W.Header().Set("Cross-Origin-Resource-Policy", "same-origin")
	c.W.Header().Set("Referrer-Policy", "no-referrer")
	c.W.Header().Set("Cache-Control", "private, no-store")
	c.W.Header().Set("X-Content-Type-Options", "nosniff")
	c.attachment = f
}

// Open under the same lock as the access check, but never hold the global
// application lock while waiting for a client to download an attachment.
func (c *Request) streamAttachment() {
	if c.attachment == nil {
		return
	}
	defer c.attachment.Close()
	_, _ = io.Copy(c.W, c.attachment)
}

func photoKeys(db M) map[string]bool {
	out := map[string]bool{}
	add := func(m M) {
		if k := str(obj(m["file"])["id"]); chatID.MatchString(k) {
			out["doc-"+k] = true
		}
		if k := str(m["photoId"]); k != "" && chatID.MatchString(k) {
			out[k] = true
		}
	}
	for _, d := range rows(db["conversations"]) {
		for _, m := range rows(d["messages"]) {
			add(m)
		}
	}
	for _, t := range rows(db["supportTickets"]) {
		add(t)
	}
	return out
}
func (a *App) purgeRemovedPhotos(before M) {
	prior := photoKeys(before)
	if len(prior) == 0 {
		return
	}
	current := photoKeys(a.db)
	for k := range prior {
		if !current[k] {
			if err := os.Remove(a.mediaPath(k)); err != nil && !os.IsNotExist(err) {
				log.Print("chat photo cleanup failed")
			}
		}
	}
}
