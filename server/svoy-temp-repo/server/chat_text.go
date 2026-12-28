package main

import (
	"strings"
	"unicode"
	"unicode/utf8"
)

// No HTML or script interpreter is involved. Keep ordinary punctuation and
// emoji, but reject hidden direction overrides, binary data and pathological
// runs of combining marks before persisting a chat message or a TXT document.
func safeChatText(s string) bool {
	if !utf8.ValidString(s) {
		return false
	}
	marks := 0
	for i, r := range s {
		switch {
		case r == '\n' || r == '\t' || r == '\r':
		case r == '\ufeff' && i == 0:
		case unicode.IsControl(r), r >= 0x202a && r <= 0x202e, r >= 0x2066 && r <= 0x2069, r == 0x200b, r == 0xfeff, r == 0x2028, r == 0x2029:
			return false
		}
		if unicode.IsMark(r) || r == 0x200c || r == 0x200d {
			marks++
			if marks > 12 {
				return false
			}
		} else {
			marks = 0
		}
	}
	return true
}

func checkedMessageText(input M) string {
	text := strings.TrimSpace(strings.ReplaceAll(str(input["text"]), "\u200b", ""))
	if len(text) > 6000 || !safeChatText(text) {
		fail(400, "Проверьте длину текста и уберите скрытые управляющие символы")
	}
	return text
}
