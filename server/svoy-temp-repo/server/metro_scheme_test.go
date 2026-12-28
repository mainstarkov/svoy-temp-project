package main

import (
	"encoding/json"
	"os"
	"testing"
)

// Markers shared on the printed map must expose every line to the picker.
func TestMetroInterchanges(t *testing.T) {
	read := func(name string) [][]any {
		t.Helper()
		raw, err := os.ReadFile("../aspart-house/" + name + ".json")
		if err != nil {
			t.Fatal(err)
		}
		var rows [][]any
		if err = json.Unmarshal(raw, &rows); err != nil {
			t.Fatal(err)
		}
		return rows
	}
	type station struct{ name, line string }
	stations := map[station]bool{}
	for _, row := range read("metro") {
		stations[station{str(row[0]), str(row[3])}] = true
	}
	hub := map[station]string{}
	counts := map[string]int{}
	coords := map[[2]float64]string{}
	for _, mark := range read("metro-points") {
		if len(mark) < 7 {
			t.Fatalf("missing interchange data %v", mark)
		}
		key := station{str(mark[0]), str(mark[1])}
		if !stations[key] {
			t.Fatalf("duplicate or unknown marker %v", key)
		}
		delete(stations, key)
		group := str(mark[5])
		hub[key] = group
		counts[group]++
		pt := [2]float64{num(mark[3]), num(mark[4])}
		if before, ok := coords[pt]; ok && (group == "" || group != before) {
			t.Errorf("unreachable line at %v: %v", pt, key)
		}
		coords[pt] = group
		if mark[6] != nil {
			b := vals(mark[6])
			if len(b) != 4 || num(b[0]) >= num(b[2]) || num(b[1]) >= num(b[3]) || num(b[2]) > 1191 || num(b[3]) > 1436 {
				t.Errorf("invalid label %v", key)
			}
		}
	}
	if len(stations) > 0 {
		t.Fatal("missing markers", stations)
	}
	for _, node := range [][]station{
		{{"ЗИЛ", "Троицкая"}, {"ЗИЛ", "МЦК"}},
		{{"Павелецкая", "Кольцевая"}, {"Павелецкая", "Замоскворецкая"}},
		{{"Третьяковская", "Калининская"}, {"Третьяковская", "Калужско-Рижская"}, {"Новокузнецкая", "Замоскворецкая"}},
		{{"Чистые пруды", "Сокольническая"}, {"Тургеневская", "Калужско-Рижская"}, {"Сретенский бульвар", "Люблинско-Дмитровская"}},
	} {
		id := hub[node[0]]
		for _, s := range node {
			if id == "" || hub[s] != id || counts[id] != len(node) {
				t.Errorf("wrong transfer %v in %v", s, node)
			}
		}
	}
	if hub[station{"Арбатская", "Арбатско-Покровская"}] == hub[station{"Арбатская", "Филевская"}] {
		t.Error("unrelated stations merged by name")
	}
}
