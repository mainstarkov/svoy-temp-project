package main

import (
	"strings"
	"testing"
)

func TestSportNames(t *testing.T) {
	for _, s := range []string{"Пиклбол", "Мини-футбол", "Баскетбол 3×3", "TRX", "Плавание 50 м", "Йога"} {
		if !validSportName(s) {
			t.Error(s)
		}
	}
	for _, s := range []string{"", "123", "Другое", "<img>", "Футбол\n", strings.Repeat("Я", 41)} {
		if validSportName(s) {
			t.Error(s)
		}
	}
}
