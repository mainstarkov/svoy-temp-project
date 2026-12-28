package main

import (
	"bytes"
	"encoding/base64"
	"image"
	"image/color"
	"image/draw"
	"image/jpeg"
)

const maxProfilePhoto = 390000

// A bare JPEG may be reused without a second lossy encode. APP0..15 and
// comments can carry thumbnails, EXIF, IPTC, XMP, ICC or camera identifiers.
// A second EOI also requires reconstruction (e.g. a concatenated image).
func bareJPEG(b []byte) bool {
	if imageMime(b) != "image/jpeg" {
		return false
	}
	for i := 1; i < len(b)-2; i++ {
		if b[i] != 0xff {
			continue
		}
		marker := b[i+1]
		if marker == 0xd9 || marker == 0xfe || marker >= 0xe0 && marker <= 0xef {
			return false
		}
	}
	return true
}

// Also covers photos written by older clients. Never fall back to the original
// container if the clean copy cannot be produced.
func privatePhoto(encoded string, upload bool) []byte {
	if len(encoded) == 0 || len(encoded) > maxProfilePhoto {
		return nil
	}
	b, err := base64.StdEncoding.DecodeString(encoded)
	if err != nil || imageMime(b) == "" {
		return nil
	}
	clean := bareJPEG(b)
	if clean && !upload {
		return b
	}
	cfg, _, err := image.DecodeConfig(bytes.NewReader(b))
	if err != nil || min(cfg.Width, cfg.Height) < 1 || max(cfg.Width, cfg.Height) > 4000 {
		return nil
	}
	img, _, err := image.Decode(bytes.NewReader(b))
	if err != nil {
		return nil
	}
	if clean {
		return b
	}
	if imageMime(b) == "image/webp" {
		flat := image.NewRGBA(img.Bounds())
		draw.Draw(flat, flat.Bounds(), image.NewUniform(color.White), image.Point{}, draw.Src)
		draw.Draw(flat, flat.Bounds(), img, img.Bounds().Min, draw.Over)
		img = flat
	}
	var out bytes.Buffer
	for _, quality := range []int{92, 82, 70, 55, 40} {
		out.Reset()
		if jpeg.Encode(&out, img, &jpeg.Options{Quality: quality}) != nil {
			return nil
		}
		if base64.StdEncoding.EncodedLen(out.Len()) <= maxProfilePhoto {
			return out.Bytes()
		}
	}
	return nil
}

func (a *App) writePrivatePhoto(c *Request, encoded string) {
	data := privatePhoto(encoded, false)
	if data == nil {
		fail(404, "Фото не найдено")
	}
	c.W.Header().Set("Content-Type", "image/jpeg")
	c.W.Header().Set("Cache-Control", "private, no-store")
	c.W.Header().Set("X-Content-Type-Options", "nosniff")
	_, _ = c.W.Write(data)
}

// A coach can resume a draft created by an older client. This response embeds
// the images directly and does not go through the profile image handler.
func privateCoachDraft(draft M) M {
	if draft == nil {
		return nil
	}
	out := copyMap(draft)
	clean := func(value any) string {
		return base64.StdEncoding.EncodeToString(privatePhoto(str(value), false))
	}
	for _, key := range []string{"photo", "certificate"} {
		if truth(out[key]) {
			out[key] = clean(out[key])
		}
	}
	if raw, ok := out["certificatePhotos"]; ok {
		images := []string{}
		for _, photo := range vals(raw) {
			if data := clean(photo); data != "" {
				images = append(images, data)
			}
		}
		out["certificatePhotos"] = images
	}
	return out
}
