package main

import (
	"bytes"
	"encoding/base64"
	"fmt"
	"image"
	"image/jpeg"
	"math"
	"strings"
	"time"
	"unicode"
)

const documentLimit = 5 << 20

var documentSlots = make(chan struct{}, 2)

type chatDocument struct {
	name string
	data []byte
}

func (a *App) beginDocument(c *Request) {
	a.mu.Lock()
	defer a.mu.Unlock()
	c.Token = c.cookie(c.sessionName())
	session := a.getSession(c)
	c.User = a.userByID(str(session["userId"]))
	if c.User == nil || session["lineId"] != c.User["lineId"] || a.accountBanned(str(session["lineId"])) {
		fail(401, "Войдите в аккаунт")
	}
	a.checkChatBan(c, time.Now())
	if !a.documents.allow(str(c.User["lineId"]), time.Now()) {
		fail(429, "Слишком много файлов. Подождите минуту.")
	}
}

// Decode outside the application lock. Only server-built, inert documents
// reach storage. The normal route checks session and recipient again.
func (a *App) prepareDocument(c *Request) {
	defer func() {
		if r := recover(); r != nil {
			if e, ok := r.(apiError); ok && e.status == 400 {
				func() { a.mu.Lock(); defer a.mu.Unlock(); a.invalidChatUpload(c, time.Now()) }()
			}
			panic(r)
		}
	}()
	c.document = parseDocument(obj(c.Input["document"]))
	delete(c.Input, "document")
}

func parseDocument(input M) *chatDocument {
	name := str(input["name"])
	if len(name) > 175 || strings.TrimSpace(name) != name || strings.HasPrefix(name, ".") || strings.Count(name, ".") != 1 ||
		strings.IndexFunc(name, func(r rune) bool {
			return !unicode.IsLetter(r) && !unicode.IsDigit(r) && !strings.ContainsRune(" ._-()", r)
		}) != -1 {
		fail(400, "Недопустимое имя файла")
	}
	doc := &chatDocument{name: name}
	if len(input) != 2 {
		fail(400, "Неверный формат документа")
	}
	switch {
	case strings.HasSuffix(name, ".txt"):
		data, e := base64.StdEncoding.Strict().DecodeString(str(input["text"]))
		if len(data) > documentLimit {
			fail(413, "Допустимый размер файла — до 5 МБ")
		}
		if e != nil || len(data) == 0 || !safeChatText(string(data)) {
			fail(400, "Нужен текстовый файл в UTF-8")
		}
		doc.data = data
	case strings.HasSuffix(name, ".pdf"):
		doc.data = buildChatPDF(vals(input["pages"]))
	default:
		fail(400, "Принимаем только PDF и TXT")
	}
	return doc
}

// Never embed the sender's PDF objects, metadata, scripts or raw streams.
// Each page becomes a fresh image in a fixed, minimal PDF structure.
func buildChatPDF(pages []any) []byte {
	if len(pages) == 0 || len(pages) > 12 {
		fail(400, "В PDF должно быть от 1 до 12 страниц")
	}
	var out bytes.Buffer
	write := func(format string, args ...any) { fmt.Fprintf(&out, format, args...) }
	out.WriteString("%PDF-1.4\n")
	offsets := []int{0}
	object := func() { offsets = append(offsets, out.Len()); write("%d 0 obj\n", len(offsets)-1) }
	object()
	out.WriteString("<< /Type /Catalog /Pages 2 0 R >>\nendobj\n")
	object()
	write("<< /Type /Pages /Count %d /Kids [", len(pages))
	for i := range pages {
		write("%d 0 R ", 3+3*i)
	}
	out.WriteString("] >>\nendobj\n")
	total := 0
	for i, page := range pages {
		raw, err := base64.StdEncoding.Strict().DecodeString(str(page))
		total += len(raw)
		if total > documentLimit {
			fail(413, "Документ больше 5 МБ")
		}
		if err != nil {
			fail(400, "Не удалось прочитать страницу")
		}
		cfg, err := jpeg.DecodeConfig(bytes.NewReader(raw))
		if err != nil || cfg.Width < 1 || cfg.Height < 1 || cfg.Width > 1440 || cfg.Height > 1440 {
			fail(400, "Неверный размер страницы")
		}
		img, err := jpeg.Decode(bytes.NewReader(raw))
		if err != nil {
			fail(400, "Неверное изображение страницы")
		}
		var clean bytes.Buffer
		if err = jpeg.Encode(&clean, img, &jpeg.Options{Quality: 90}); err != nil {
			fail(400, "Не удалось обработать страницу")
		}
		colors := "DeviceRGB"
		if _, ok := img.(*image.Gray); ok {
			colors = "DeviceGray"
		}
		w, h := cfg.Width, cfg.Height
		object()
		write("<< /Type /Page /Parent 2 0 R /MediaBox [0 0 %d %d] /Resources << /XObject << /Im %d 0 R >> >> /Contents %d 0 R >>\nendobj\n", w, h, 4+3*i, 5+3*i)
		object()
		write("<< /Type /XObject /Subtype /Image /Width %d /Height %d /ColorSpace /%s /BitsPerComponent 8 /Filter /DCTDecode /Length %d >>\nstream\n", w, h, colors, clean.Len())
		out.Write(clean.Bytes())
		out.WriteString("\nendstream\nendobj\n")
		cmd := fmt.Sprintf("q %d 0 0 %d 0 0 cm /Im Do Q\n", w, h)
		object()
		write("<< /Length %d >>\nstream\n%sendstream\nendobj\n", len(cmd), cmd)
		if out.Len() > documentLimit {
			fail(413, "Копия PDF больше 5 МБ. Разделите документ.")
		}
	}
	start := out.Len()
	write("xref\n0 %d\n0000000000 65535 f \n", len(offsets))
	for _, off := range offsets[1:] {
		write("%010d 00000 n \n", off)
	}
	write("trailer\n<< /Size %d /Root 1 0 R >>\nstartxref\n%d\n%%%%EOF\n", len(offsets), start)
	if out.Len() > documentLimit {
		fail(413, "Копия PDF больше 5 МБ")
	}
	return out.Bytes()
}

func chatPoint(raw any) M {
	point := obj(raw)
	coord := func(key string, limit float64) float64 {
		value, ok := point[key].(float64)
		if !ok || math.IsNaN(value) || math.Abs(value) > limit {
			fail(400, "Проверьте координаты точки")
		}
		return math.Round(value*1e6) / 1e6
	}
	if len(point) != 3 {
		fail(400, "Нужна одна точка с точностью")
	}
	accuracy := coord("accuracy", 2000)
	if accuracy <= 0 {
		fail(400, "Проверьте точность геолокации")
	}
	return M{"lat": coord("lat", 90), "lon": coord("lon", 180), "accuracy": math.Ceil(accuracy)}
}
