package main

import (
	"bytes"
	"encoding/base64"
	"image"
	_ "image/jpeg"
	_ "image/png"
	"slices"
)

func checkCertificatePhotos(photos, saved []any) []string {
	checked := make([]string, len(photos))
	for i, photo := range photos {
		if slices.ContainsFunc(saved, func(previous any) bool { return str(previous) == str(photo) }) {
			checked[i] = validImage(photo, "Некорректное фото документа")
		} else {
			checked[i] = checkCertificatePhoto(photo)
		}
	}
	return checked
}

func checkCertificatePhoto(value any) string {
	const invalid = "Загрузите чёткое фото грамоты целиком, чтобы был виден текст"
	encoded := validImage(value, invalid)
	raw, _ := base64.StdEncoding.DecodeString(encoded)
	config, _, err := image.DecodeConfig(bytes.NewReader(raw))
	if err != nil || min(config.Width, config.Height) < 280 || max(config.Width, config.Height) > 4000 {
		fail(400, invalid)
	}
	photo, _, err := image.Decode(bytes.NewReader(raw))
	if err != nil {
		fail(400, invalid)
	}

	// Look for a light paper region and enough text-like changes in brightness.
	// This is an upload quality check. Authenticity is reviewed by a moderator.
	const samples = 160
	var transitions, paper int
	for y := 0; y < samples; y++ {
		previous := 0
		for x := 0; x < samples; x++ {
			r, g, b, a := photo.At(photo.Bounds().Min.X+x*config.Width/samples, photo.Bounds().Min.Y+y*config.Height/samples).RGBA()
			red, green, blue := int(r>>8), int(g>>8), int(b>>8)
			brightness := (red*3 + green*6 + blue) / 10
			if a == 65535 && brightness >= 145 && max(red, green, blue)-min(red, green, blue) < 65 {
				paper++
			}
			if x > 0 && max(previous-brightness, brightness-previous) >= 38 {
				transitions++
			}
			previous = brightness
		}
	}
	if paper < samples*samples/7 || transitions < samples {
		fail(400, "На снимке не видно читаемого документа. Сфотографируйте грамоту целиком при хорошем освещении")
	}
	return encoded
}
