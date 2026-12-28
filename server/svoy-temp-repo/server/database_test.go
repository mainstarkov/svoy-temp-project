package main

import (
	"encoding/json"
	"os"
	"path/filepath"
	"testing"
)

func TestProfileStoreSeparatesAccountsAndSeedsSharedCatalogs(t *testing.T) {
	root := t.TempDir()
	legacy := filepath.Join(root, "legacy.json")
	legacyState := M{"users": []M{
		{"id": "coach-id", "lineId": "identity-1", "role": "coach", "name": "Тренер", "review": M{"status": "pending"}, "coach": M{"name": "Тренер", "sport": "Бокс", "place": "Динамо", "point": []any{55.789, 37.558}}},
		{"id": "athlete-id", "lineId": "identity-2", "role": "athlete", "name": "Спортсмен", "goal": "Выносливость"},
	}, "bookings": []M{}, "conversations": []M{}}
	data, err := json.Marshal(legacyState)
	if err != nil {
		t.Fatal(err)
	}
	if err = os.WriteFile(legacy, data, 0600); err != nil {
		t.Fatal(err)
	}
	store, err := openProfileStore(filepath.Join(root, "profiles.db"))
	if err != nil {
		t.Fatal(err)
	}
	defer store.close()
	loaded, err := store.load(legacy)
	if err != nil {
		t.Fatal(err)
	}
	if len(rows(loaded["users"])) != 2 {
		t.Fatalf("profiles not restored: %#v", loaded["users"])
	}
	var coaches, athletes, pending int
	if err = store.db.QueryRow(`SELECT count(*) FROM coach_profiles`).Scan(&coaches); err != nil {
		t.Fatal(err)
	}
	if err = store.db.QueryRow(`SELECT count(*) FROM athlete_profiles`).Scan(&athletes); err != nil {
		t.Fatal(err)
	}
	if err = store.db.QueryRow(`SELECT is_published FROM coach_profiles WHERE id='coach-id'`).Scan(&pending); err != nil {
		t.Fatal(err)
	}
	if coaches != 1 || athletes != 1 || pending != 0 {
		t.Fatalf("unexpected profile tables/counts: %d %d %d", coaches, athletes, pending)
	}
	users := rows(loaded["users"])
	users[0]["review"] = M{"status": "approved", "version": 1}
	completeMarketplaceFixture(users[0])
	loaded["users"] = users
	if err = store.save(loaded); err != nil {
		t.Fatal(err)
	}
	if err = store.db.QueryRow(`SELECT is_published FROM coach_profiles WHERE id='coach-id'`).Scan(&pending); err != nil {
		t.Fatal(err)
	}
	if pending != 1 {
		t.Fatal("admin approval did not persist is_published=true")
	}
	if err = store.seedStations(filepath.Join("..", "aspart-house")); err != nil {
		t.Fatal(err)
	}
	if err = store.seedDemos(filepath.Join("migrations", "demo_profiles.json"), false); err != nil {
		t.Fatal(err)
	}
	if err = store.seedSports(filepath.Join("migrations", "sport_types.json")); err != nil {
		t.Fatal(err)
	}
	var demoName string
	if err = store.db.QueryRow(`SELECT name FROM coach_profiles WHERE id='kirill'`).Scan(&demoName); err != nil {
		t.Fatal(err)
	}
	if demoName != "Иванов Иван Иванович" {
		t.Fatalf("demo FIO order is wrong: %s", demoName)
	}
	var demoPublished int
	if err = store.db.QueryRow(`SELECT is_published FROM coach_profiles WHERE id='kirill'`).Scan(&demoPublished); err != nil {
		t.Fatal(err)
	}
	if demoPublished != 1 {
		t.Fatalf("demo should be visible: %d", demoPublished)
	}
	stats := store.landingStats()
	if num(stats["coaches"]) != 10 || num(stats["athletes"]) != 1 {
		t.Fatalf("landing counts do not match profile tables: %#v", stats)
	}
	locations, stations, err := store.locations()
	if err != nil {
		t.Fatal(err)
	}
	if len(locations["Динамо"]) != 2 || len(stations) == 0 {
		t.Fatal("database-backed metro locations were not seeded")
	}
}

func TestProfileStoreImportsLocalDatabaseCopyWithoutChangingSource(t *testing.T) {
	source := filepath.Join("..", "..", "work", "aspart-house-data.json")
	if _, err := os.Stat(source); err != nil {
		t.Skip("local application-data copy is not present")
	}
	store, err := openProfileStore(filepath.Join(t.TempDir(), "copied-data.db"))
	if err != nil {
		t.Fatal(err)
	}
	defer store.close()
	state, err := store.load(source)
	if err != nil {
		t.Fatal(err)
	}
	if len(rows(state["users"])) != 12 {
		t.Fatalf("profile count changed during import: %d", len(rows(state["users"])))
	}
	var coaches, athletes int
	for _, query := range []struct {
		query       string
		destination *int
	}{
		{`SELECT count(*) FROM coach_profiles`, &coaches}, {`SELECT count(*) FROM athlete_profiles`, &athletes},
	} {
		if err = store.db.QueryRow(query.query).Scan(query.destination); err != nil {
			t.Fatal(err)
		}
	}
	if coaches+athletes != 12 {
		t.Fatalf("local data copy import mismatch: profile rows=%d", coaches+athletes)
	}
	reopened, err := store.load("")
	if err != nil || len(rows(reopened["users"])) != 12 {
		t.Fatalf("database reopen did not restore all profiles: %v", err)
	}
}

func TestProfileNumbersStayStableAcrossSaves(t *testing.T) {
	path := filepath.Join(t.TempDir(), "numbered.db")
	store, err := openProfileStore(path)
	if err != nil {
		t.Fatal(err)
	}
	athlete := M{"id": "old-athlete", "role": "athlete", "name": "Спортсмен"}
	coach := M{"id": "old-coach", "role": "coach", "name": "Тренер"}
	state := M{"users": []M{athlete, coach}, "conversations": []M{{"athleteId": athlete["id"], "coachId": coach["id"]}}}
	if err := store.save(state); err != nil {
		t.Fatal(err)
	}
	if athlete["profileNumber"] != int64(1) || coach["profileNumber"] != int64(2) {
		t.Fatal("unexpected initial numbers")
	}
	newcomer := M{"id": "new-athlete", "role": "athlete", "name": "Новый спортсмен"}
	state["users"] = []M{coach, newcomer, athlete}
	if err := store.save(state); err != nil {
		t.Fatal(err)
	}
	store.close()
	store, err = openProfileStore(path)
	if err != nil {
		t.Fatal(err)
	}
	defer store.close()
	state, err = store.load("")
	if err != nil {
		t.Fatal(err)
	}
	expected := map[string]int64{"old-athlete": 1, "old-coach": 2, "new-athlete": 3}
	for _, user := range rows(state["users"]) {
		if user["profileNumber"] != expected[str(user["id"])] {
			t.Fatal("profile number changed")
		}
	}
	chat := rows(state["conversations"])[0]
	if chat["athleteId"] != "old-athlete" || chat["coachId"] != "old-coach" {
		t.Fatal("legacy conversation references changed")
	}
}

func TestMetroDirectoryUpgrade(t *testing.T) {
	store, err := openProfileStore(filepath.Join(t.TempDir(), "profiles.db"))
	if err != nil {
		t.Fatal(err)
	}
	defer store.close()
	_, err = store.db.Exec(`INSERT INTO metro_locations(name,latitude,longitude) VALUES('Каширская',55.65,37.65);
	INSERT INTO metro_directory(position,payload) VALUES(3,'["Каширская",55.65,37.65,"Замоскворецкая","008800"]')`)
	if err != nil {
		t.Fatal(err)
	}
	dir := filepath.Join("..", "aspart-house")
	for range 2 {
		if err := store.seedStations(dir); err != nil {
			t.Fatal(err)
		}
	}
	loc, rows, err := store.locations()
	if err != nil {
		t.Fatal(err)
	}
	if loc["Каширская"][0] != 55.65 || len(loc["Коптево"]) != 2 {
		t.Fatal("existing or new station missing")
	}
	points, err := os.ReadFile(filepath.Join(dir, "metro-points.json"))
	if err != nil {
		t.Fatal(err)
	}
	var marks [][]any
	if err = json.Unmarshal(points, &marks); err != nil {
		t.Fatal(err)
	}
	left := map[[2]string]bool{}
	for _, r := range rows {
		left[[2]string{str(r[0]), str(r[3])}] = true
	}
	if len(rows) != len(left) || len(rows) != len(marks) || len(rows) < 452 {
		t.Fatalf("invalid station count %d", len(rows))
	}
	for _, m := range marks {
		k := [2]string{str(m[0]), str(m[1])}
		if !left[k] || num(m[3]) <= 0 || num(m[3]) > 1191 || num(m[4]) <= 0 || num(m[4]) > 1684 {
			t.Fatalf("invalid map point %v", m)
		}
		delete(left, k)
	}
}
