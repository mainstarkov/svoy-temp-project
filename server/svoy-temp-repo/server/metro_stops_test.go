package main

import (
	"encoding/json"
	"testing"
)

func TestMetroAlternatives(t *testing.T) {
	a := App{metroData: [][]any{{"Курская", 55., 37., "Кольцевая"}, {"Курская", 55., 37., "Арбатско-Покровская"}, {"Чистые пруды", 55., 37., "Сокольническая"}}}
	k := M{"name": "Курская", "line": "Кольцевая", "lat": 55}
	c := M{"name": "Чистые пруды", "line": "Сокольническая"}
	other := M{"name": "Курская", "line": "Арбатско-Покровская"}
	selected := a.metroStops(M{"metroStops": []any{k, other, c}}, nil, "place", "Курская", "Кольцевая")
	if len(selected) != 3 || len(selected[0]) != 2 {
		t.Fatal(selected)
	}
	raw, _ := json.Marshal(M{"place": "Курская", "metroStops": selected})
	var prior M
	json.Unmarshal(raw, &prior)
	if len(a.metroStops(M{}, prior, "place", "Курская", "")) != 3 || len(a.metroStops(M{}, prior, "place", "Чистые пруды", "")) != 0 {
		t.Fatal("old client")
	}
	if len(a.metroStops(M{"metroStops": []any{}}, prior, "preferredMetro", "", "")) != 0 {
		t.Fatal("clear")
	}
	for _, bad := range []any{nil, "invalid", []any{c}, []any{}, []any{k, k}, []any{k, nil}, []any{k, M{"name": "Курская", "line": "Сокольническая"}}} {
		func() {
			defer func() {
				if _, ok := recover().(apiError); !ok {
					t.Errorf("accepted %v", bad)
				}
			}()
			a.metroStops(M{"metroStops": bad}, nil, "metro", "Курская", "Кольцевая")
		}()
	}
}

func TestMetroRailProfile(t *testing.T) {
	store, err := openProfileStore(t.TempDir() + "/profiles.db")
	if err != nil {
		t.Fatal(err)
	}
	defer store.close()
	if err = store.seedStations("../aspart-house"); err != nil {
		t.Fatal(err)
	}
	_, data, err := store.locations()
	if err != nil {
		t.Fatal(err)
	}
	app := App{metroData: data}
	stops := []any{
		M{"name": "Аминьевская", "line": "МЦД-4"},
		M{"name": "Коптево", "line": "МЦК"},
		M{"name": "Каширская", "line": "Большая кольцевая линия"},
		M{"name": "Каширская", "line": "Замоскворецкая"},
	}
	for _, field := range []string{"preferredMetro", "place"} {
		saved := app.metroStops(M{"metroStops": stops}, nil, field, "Аминьевская", "МЦД-4")
		if len(saved) != len(stops) {
			t.Fatalf("lost selections for %s", field)
		}
		for i, row := range saved {
			if row["name"] != obj(stops[i])["name"] || row["line"] != obj(stops[i])["line"] {
				t.Fatalf("incorrect order or branch for %s", field)
			}
		}
	}
}

func TestBasicProfileInterchangesAfterMetroUpgrade(t *testing.T) {
	store, err := openProfileStore(t.TempDir() + "/profiles.db")
	if err != nil {
		t.Fatal(err)
	}
	defer store.close()
	if err = store.seedStations("../aspart-house"); err != nil {
		t.Fatal(err)
	}
	_, data, err := store.locations()
	if err != nil {
		t.Fatal(err)
	}
	app := App{metroData: data}
	stops := []any{M{"name": "Стахановская", "line": "Некрасовская"}, M{"name": "Чухлинка", "line": "МЦД-4"}, M{"name": "Перово", "line": "МЦД-3"}, M{"name": "Нижегородская", "line": "Большая кольцевая линия"}, M{"name": "Нижегородская", "line": "МЦК"}}
	for _, field := range []string{"preferredMetro", "place"} {
		saved := app.metroStops(M{"metroStops": stops}, nil, field, "Стахановская", "Некрасовская")
		got, _ := json.Marshal(saved)
		want, _ := json.Marshal(stops)
		if string(got) != string(want) {
			t.Fatalf("%s: %s", field, got)
		}
	}
}
