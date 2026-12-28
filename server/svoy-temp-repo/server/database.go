package main

import (
	"database/sql"
	"embed"
	"encoding/json"
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"strings"

	_ "modernc.org/sqlite"
)

//go:embed migrations/*.json
var bundledMigrations embed.FS

func readMigration(path string, bundled bool) ([]byte, error) {
	data, err := os.ReadFile(path)
	if bundled && errors.Is(err, os.ErrNotExist) {
		return bundledMigrations.ReadFile("migrations/" + filepath.Base(path))
	}
	return data, err
}

type profileStore struct{ db *sql.DB }

func openProfileStore(path string) (*profileStore, error) {
	if err := os.MkdirAll(filepath.Dir(path), 0700); err != nil {
		return nil, err
	}
	file, err := os.OpenFile(path, os.O_CREATE|os.O_RDWR, 0600)
	if err != nil {
		return nil, err
	}
	permissionErr := file.Chmod(0600)
	closeErr := file.Close()
	if err := errors.Join(permissionErr, closeErr); err != nil {
		return nil, err
	}
	for _, suffix := range []string{"-wal", "-shm", "-journal"} {
		if err := os.Chmod(path+suffix, 0600); err != nil && !errors.Is(err, os.ErrNotExist) {
			return nil, err
		}
	}
	db, err := sql.Open("sqlite", path)
	if err != nil {
		return nil, err
	}
	db.SetMaxOpenConns(1)
	store := &profileStore{db: db}
	for _, statement := range []string{
		`PRAGMA journal_mode=WAL`,
		`PRAGMA busy_timeout=5000`,
		`CREATE TABLE IF NOT EXISTS app_state (id INTEGER PRIMARY KEY CHECK (id = 1), payload TEXT NOT NULL)`,
		`CREATE TABLE IF NOT EXISTS profile_numbers (profile_number INTEGER PRIMARY KEY AUTOINCREMENT, id TEXT NOT NULL UNIQUE)`,
		`CREATE TABLE IF NOT EXISTS metro_directory (position INTEGER PRIMARY KEY, payload TEXT NOT NULL)`,
		`CREATE TABLE IF NOT EXISTS coach_profiles (
			profile_number INTEGER PRIMARY KEY, id TEXT NOT NULL UNIQUE, identity_id TEXT, name TEXT NOT NULL, first_name TEXT, last_name TEXT, patronymic TEXT,
			sport TEXT, specialty TEXT, place TEXT, latitude REAL, longitude REAL, price INTEGER,
			is_published INTEGER NOT NULL DEFAULT 0, is_demo INTEGER NOT NULL DEFAULT 0, data_json TEXT NOT NULL
		)`,
		`CREATE UNIQUE INDEX IF NOT EXISTS coach_profiles_identity_idx ON coach_profiles(identity_id) WHERE identity_id IS NOT NULL AND identity_id <> ''`,
		`CREATE TABLE IF NOT EXISTS athlete_profiles (
			profile_number INTEGER PRIMARY KEY, id TEXT NOT NULL UNIQUE, identity_id TEXT, name TEXT NOT NULL, first_name TEXT, last_name TEXT, patronymic TEXT,
			goal TEXT, preferred_metro TEXT, data_json TEXT NOT NULL
		)`,
		`CREATE UNIQUE INDEX IF NOT EXISTS athlete_profiles_identity_idx ON athlete_profiles(identity_id) WHERE identity_id IS NOT NULL AND identity_id <> ''`,
		`CREATE TABLE IF NOT EXISTS sport_types (name TEXT PRIMARY KEY)`,
		`CREATE TABLE IF NOT EXISTS metro_locations (
			name TEXT PRIMARY KEY, latitude REAL NOT NULL, longitude REAL NOT NULL, line_name TEXT NOT NULL DEFAULT '', color TEXT NOT NULL DEFAULT ''
		)`,
	} {
		if _, err = db.Exec(statement); err != nil {
			db.Close()
			return nil, err
		}
	}
	return store, nil
}

func (s *profileStore) close() { _ = s.db.Close() }

func (s *profileStore) load(legacyPath string) (M, error) {
	var payload string
	err := s.db.QueryRow(`SELECT payload FROM app_state WHERE id = 1`).Scan(&payload)
	var state M
	switch {
	case err == nil:
		if err = json.Unmarshal([]byte(payload), &state); err != nil {
			return nil, fmt.Errorf("decode sqlite app state: %w", err)
		}
	case errors.Is(err, sql.ErrNoRows):
		state = M{"bookings": []M{}}
		if legacyPath != "" {
			if raw, readErr := os.ReadFile(legacyPath); readErr == nil {
				if json.Unmarshal(raw, &state) != nil || state == nil {
					return nil, errors.New("invalid legacy application database")
				}
			} else if !errors.Is(readErr, os.ErrNotExist) {
				return nil, readErr
			}
		}
		if err = s.save(state); err != nil {
			return nil, err
		}
	default:
		return nil, err
	}
	profiles, err := s.profiles()
	if err != nil {
		return nil, err
	}
	state["users"] = profiles
	return state, nil
}

func (s *profileStore) save(state M) error {
	tx, err := s.db.Begin()
	if err != nil {
		return err
	}
	defer tx.Rollback()
	payloadState := copyMap(state)
	delete(payloadState, "users")
	payload, err := json.Marshal(payloadState)
	if err != nil {
		return err
	}
	if _, err = tx.Exec(`INSERT INTO app_state(id,payload) VALUES(1,?) ON CONFLICT(id) DO UPDATE SET payload=excluded.payload`, string(payload)); err != nil {
		return err
	}
	if _, err = tx.Exec(`DELETE FROM coach_profiles`); err != nil {
		return err
	}
	if _, err = tx.Exec(`DELETE FROM athlete_profiles`); err != nil {
		return err
	}
	coachStmt, err := tx.Prepare(`INSERT INTO coach_profiles
		(profile_number,id,identity_id,name,first_name,last_name,patronymic,sport,specialty,place,latitude,longitude,price,is_published,is_demo,data_json)
		VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)`)
	if err != nil {
		return err
	}
	defer coachStmt.Close()
	athleteStmt, err := tx.Prepare(`INSERT INTO athlete_profiles
		(profile_number,id,identity_id,name,first_name,last_name,patronymic,goal,preferred_metro,data_json)
		VALUES(?,?,?,?,?,?,?,?,?,?)`)
	if err != nil {
		return err
	}
	defer athleteStmt.Close()
	users := rows(state["users"])
	numbers := make([]int64, len(users))
	for i, user := range users {
		if str(user["role"]) != "coach" && str(user["role"]) != "athlete" {
			return fmt.Errorf("unsupported profile role %q", user["role"])
		}
		number, err := reserveProfileNumber(tx, str(user["id"]))
		if err != nil {
			return err
		}
		numbers[i] = number

		encoded, marshalErr := json.Marshal(user)
		if marshalErr != nil {
			return marshalErr
		}
		identity, profileName := str(user["lineId"]), str(user["name"])
		if profileName == "" {
			profileName = "Пользователь"
		}
		switch str(user["role"]) {
		case "coach":
			coach := obj(user["coach"])
			point := vals(coach["point"])
			var latitude, longitude any
			if len(point) >= 2 {
				latitude, longitude = point[0], point[1]
			}
			publication, demo := 0, 0
			if published(user) {
				publication = 1
			}
			if truth(user["isDemo"]) {
				demo = 1
				publication = 1
			}
			if _, err = coachStmt.Exec(number, str(user["id"]), identity, first(str(coach["name"]), profileName), first(coach["firstName"], user["firstName"]), first(coach["lastName"], user["lastName"]), first(coach["patronymic"], user["patronymic"]), coach["sport"], coach["specialty"], coach["place"], latitude, longitude, coach["price"], publication, demo, string(encoded)); err != nil {
				return err
			}
			if sport := strings.TrimSpace(str(coach["sport"])); sport != "" {
				if _, err = tx.Exec(`INSERT OR IGNORE INTO sport_types(name) VALUES(?)`, sport); err != nil {
					return err
				}
			}
		case "athlete":
			if _, err = athleteStmt.Exec(number, str(user["id"]), identity, profileName, user["firstName"], user["lastName"], user["patronymic"], user["goal"], user["preferredMetro"], string(encoded)); err != nil {
				return err
			}
		}
	}
	if err := tx.Commit(); err != nil {
		return err
	}
	for i, user := range users {
		user["profileNumber"] = numbers[i]
	}
	return nil
}

func reserveProfileNumber(tx *sql.Tx, id string) (int64, error) {
	if id == "" {
		return 0, errors.New("profile has no legacy ID")
	}
	if _, err := tx.Exec(`INSERT INTO profile_numbers(id) SELECT ? WHERE NOT EXISTS (SELECT 1 FROM profile_numbers WHERE id=?)`, id, id); err != nil {
		return 0, err
	}
	var number int64
	err := tx.QueryRow(`SELECT profile_number FROM profile_numbers WHERE id=?`, id).Scan(&number)
	return number, err

}

func (s *profileStore) profiles() ([]M, error) {
	profiles := []M{}
	for _, table := range []string{"coach_profiles", "athlete_profiles"} {
		rows, err := s.db.Query(`SELECT profile_number,data_json FROM ` + table + ` ORDER BY rowid`)
		if err != nil {
			return nil, err
		}
		for rows.Next() {
			var data string
			var number int64
			profile := M{}
			if err = rows.Scan(&number, &data); err == nil {
				err = json.Unmarshal([]byte(data), &profile)
			}
			if err != nil {
				rows.Close()
				return nil, err
			}
			profile["profileNumber"] = number
			profiles = append(profiles, profile)
		}
		if err = rows.Err(); err != nil {
			rows.Close()
			return nil, err
		}
		rows.Close()
	}
	return profiles, nil
}

func (s *profileStore) locations() (map[string][]float64, [][]any, error) {
	rows, err := s.db.Query(`SELECT name,latitude,longitude,line_name,color FROM metro_locations ORDER BY name`)
	if err != nil {
		return nil, nil, err
	}
	defer rows.Close()
	locations, stations := map[string][]float64{}, [][]any{}
	for rows.Next() {
		var name, line, color string
		var latitude, longitude float64
		if err = rows.Scan(&name, &latitude, &longitude, &line, &color); err != nil {
			return nil, nil, err
		}
		locations[name] = []float64{latitude, longitude}
		if line != "" {
			stations = append(stations, []any{name, latitude, longitude, line, color})
		}
	}
	if err := rows.Err(); err != nil {
		return nil, nil, err
	}
	rows.Close()
	directory, err := s.db.Query(`SELECT payload FROM metro_directory ORDER BY position`)
	if err != nil {
		return nil, nil, err
	}
	defer directory.Close()
	exact := [][]any{}
	for directory.Next() {
		var payload string
		var station []any
		if err := directory.Scan(&payload); err != nil {
			return nil, nil, err
		}
		if err := json.Unmarshal([]byte(payload), &station); err != nil {
			return nil, nil, err
		}
		exact = append(exact, station)
	}
	if len(exact) > 0 {
		stations = exact
	}
	return locations, stations, directory.Err()
}

func (s *profileStore) seedStations(siteDir string) error {
	var count int
	if err := s.db.QueryRow(`SELECT count(*) FROM metro_locations`).Scan(&count); err != nil {
		return err
	}
	raw, err := os.ReadFile(filepath.Join(siteDir, "metro.json"))
	if count > 0 && errors.Is(err, os.ErrNotExist) {
		return nil // database-only installations
	}
	if err != nil {
		return err
	}
	var stations [][]any
	if err = json.Unmarshal(raw, &stations); err != nil {
		return err
	}
	tx, err := s.db.Begin()
	if err != nil {
		return err
	}
	defer tx.Rollback()
	// Keep previously saved name/line pairs and existing search centres.
	seen := map[[2]string]bool{}
	var next int
	if count > 0 {
		rows, err := tx.Query(`SELECT position,json_extract(payload,'$[0]'),coalesce(json_extract(payload,'$[3]'),'') FROM metro_directory ORDER BY position`)
		if err != nil {
			return err
		}
		defer rows.Close()
		for rows.Next() {
			var name, line string
			if err := rows.Scan(&next, &name, &line); err != nil {
				return err
			}
			next++
			seen[[2]string{name, line}] = true
		}
		if err := rows.Err(); err != nil {
			return err
		}
		rows.Close()
	}
	insert, err := tx.Prepare(`INSERT OR IGNORE INTO metro_locations(name,latitude,longitude,line_name,color) VALUES(?,?,?,?,?)`)
	if err != nil {
		return err
	}
	defer insert.Close()
	for _, station := range stations {
		if len(station) < 5 {
			return fmt.Errorf("incomplete metro station")
		}
		key := [2]string{str(station[0]), str(station[3])}
		if seen[key] {
			continue
		}
		seen[key] = true
		payload, err := json.Marshal(station)
		if err != nil {
			return err
		}
		if _, err := tx.Exec(`INSERT INTO metro_directory(position,payload) VALUES(?,?)`, next, string(payload)); err != nil {
			return err
		}
		next++
		if _, err = insert.Exec(key[0], num(station[1]), num(station[2]), key[1], str(station[4])); err != nil {
			return err
		}
	}
	if count > 0 {
		return tx.Commit()
	}
	referencePath := filepath.Join(siteDir, "migrations", "reference_locations.json")
	if raw, readErr := readMigration(referencePath, true); readErr == nil {
		var reference [][]any
		if err = json.Unmarshal(raw, &reference); err != nil {
			return err
		}
		for _, item := range reference {
			if len(item) < 3 {
				continue
			}
			if _, err = tx.Exec(`INSERT INTO metro_locations(name,latitude,longitude) VALUES(?,?,?) ON CONFLICT(name) DO UPDATE SET latitude=excluded.latitude,longitude=excluded.longitude`, str(item[0]), num(item[1]), num(item[2])); err != nil {
				return err
			}
		}
	} else if !errors.Is(readErr, os.ErrNotExist) {
		return readErr
	}
	return tx.Commit()
}

func (s *profileStore) seedSports(seedPath string) error {
	if seedPath == "" {
		return nil
	}
	raw, err := readMigration(seedPath, true)
	if err != nil {
		return err
	}
	var sports []string
	if err = json.Unmarshal(raw, &sports); err != nil {
		return err
	}
	for _, name := range sports {
		if sport := strings.TrimSpace(name); sport != "" {
			if _, err = s.db.Exec(`INSERT OR IGNORE INTO sport_types(name) VALUES(?)`, sport); err != nil {
				return err
			}
		}
	}
	return nil
}

func (s *profileStore) seedDemos(seedPath string, bundled bool) error {
	var count int
	if err := s.db.QueryRow(`SELECT count(*) FROM coach_profiles WHERE is_demo=1`).Scan(&count); err != nil || count > 0 {
		return err
	}
	if seedPath == "" {
		return nil
	}
	raw, err := readMigration(seedPath, bundled)
	if err != nil {
		return err
	}
	var demos []M
	if err = json.Unmarshal(raw, &demos); err != nil {
		return err
	}
	users := []M{}
	for _, demo := range demos {
		id := str(demo["id"])
		if id == "" {
			continue
		}
		name := str(demo["name"])
		coach := copyMap(demo)
		coach["id"] = id
		coach["samplePhoto"] = "/coach-" + id + ".jpg"
		users = append(users, M{"id": id, "name": name, "firstName": demo["firstName"], "lastName": demo["lastName"], "patronymic": demo["patronymic"], "role": "coach", "isDemo": true, "review": M{"status": "approved", "version": 1}, "coach": coach})
	}
	tx, err := s.db.Begin()
	if err != nil {
		return err
	}
	defer tx.Rollback()
	for _, user := range users {
		number, err := reserveProfileNumber(tx, str(user["id"]))
		if err != nil {
			return err
		}
		data, marshalErr := json.Marshal(user)
		if marshalErr != nil {
			return marshalErr
		}
		coach := obj(user["coach"])
		point := vals(coach["point"])
		var latitude, longitude any
		if len(point) > 1 {
			latitude, longitude = point[0], point[1]
		}
		_, err = tx.Exec(`INSERT OR IGNORE INTO coach_profiles
			(profile_number,id,name,first_name,last_name,patronymic,sport,specialty,place,latitude,longitude,price,is_published,is_demo,data_json)
			VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,1,?)`, number, user["id"], user["name"], user["firstName"], user["lastName"], user["patronymic"], coach["sport"], coach["specialty"], coach["place"], latitude, longitude, coach["price"], 1, string(data))
		if err != nil {
			return err
		}
	}
	for _, user := range users {
		if _, err = tx.Exec(`INSERT OR IGNORE INTO sport_types(name) VALUES(?)`, str(obj(user["coach"])["sport"])); err != nil {
			return err
		}
	}
	return tx.Commit()
}

func (s *profileStore) landingStats() M {
	var coaches, athletes int
	if err := s.db.QueryRow(`SELECT count(*) FROM coach_profiles WHERE is_published=1`).Scan(&coaches); err != nil {
		coaches = 0
	}
	if err := s.db.QueryRow(`SELECT count(*) FROM athlete_profiles`).Scan(&athletes); err != nil {
		athletes = 0
	}
	return M{"coaches": coaches, "athletes": athletes}
}

func (s *profileStore) sportNames() []string {
	rows, err := s.db.Query(`SELECT name FROM sport_types ORDER BY name`)
	if err != nil {
		return []string{}
	}
	defer rows.Close()
	items := []string{}
	for rows.Next() {
		var item string
		if rows.Scan(&item) != nil {
			return []string{}
		}
		items = append(items, item)
	}
	return items
}

func (s *profileStore) referenceCounts() (int, int, error) {
	var coaches, athletes int
	if err := s.db.QueryRow(`SELECT count(*) FROM coach_profiles WHERE is_published=1`).Scan(&coaches); err != nil {
		return 0, 0, err
	}
	if err := s.db.QueryRow(`SELECT count(*) FROM athlete_profiles`).Scan(&athletes); err != nil {
		return 0, 0, err
	}
	return coaches, athletes, nil
}

func (s *profileStore) seedLegacySports(users []M) error {
	for _, user := range users {
		if coach := obj(user["coach"]); coach != nil {
			if sport := strings.TrimSpace(str(coach["sport"])); sport != "" {
				if _, err := s.db.Exec(`INSERT OR IGNORE INTO sport_types(name) VALUES(?)`, sport); err != nil {
					return err
				}
			}
		}
	}
	return nil
}
