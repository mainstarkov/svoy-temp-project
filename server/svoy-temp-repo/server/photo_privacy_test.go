package main

import (
	"bytes"
	"encoding/base64"
	"image"
	"image/jpeg"
	"testing"
)

func TestPrivatePhotoRemovesCameraTags(t *testing.T) {
	var raw bytes.Buffer
	if err := jpeg.Encode(&raw, image.NewGray(image.Rect(0, 0, 320, 480)), nil); err != nil {
		t.Fatal(err)
	}
	var tagged bytes.Buffer
	tagged.Write(raw.Bytes()[:2])
	for _, m := range []byte{0xe0, 0xe1, 0xe2, 0xed, 0xfe} {
		tag := []byte("Exif\x00\x00GPSLatitude:55.751 XMP IPTC CAMERA_SERIAL")
		tagged.Write([]byte{0xff, m, 0, byte(len(tag) + 2)})
		tagged.Write(tag)
	}
	tagged.Write(raw.Bytes()[2:])
	encoded := base64.StdEncoding.EncodeToString(tagged.Bytes())
	draft := M{"photo": encoded, "certificatePhotos": []any{encoded, "broken"}, "name": "Иван"}
	visible := privateCoachDraft(draft)
	photos := vals(visible["certificatePhotos"])
	if len(photos) != 1 || visible["photo"] != photos[0] || visible["photo"] == encoded || visible["name"] != "Иван" || draft["photo"] != encoded || len(vals(draft["certificatePhotos"])) != 2 {
		t.Fatal("draft sanitization failed")
	}
	for _, upload := range []bool{false, true} {
		out := privatePhoto(encoded, upload)
		cfg, err := jpeg.DecodeConfig(bytes.NewReader(out))
		if err != nil || cfg.Width != 320 || cfg.Height != 480 || !bareJPEG(out) || bytes.Contains(out, []byte("CAMERA_SERIAL")) {
			t.Fatalf("metadata or invalid image: %v", err)
		}
		if !bytes.Equal(out, privatePhoto(base64.StdEncoding.EncodeToString(out), true)) {
			t.Fatal("repeated upload changed clean photo")
		}
	}
	if privatePhoto(base64.StdEncoding.EncodeToString([]byte{255, 216, 255, 1, 255, 217}), true) != nil {
		t.Fatal("accepted broken photo")
	}
}
