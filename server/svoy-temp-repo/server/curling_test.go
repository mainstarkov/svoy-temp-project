package main

import (
	"net/http/httptest"
	"path/filepath"
	"testing"
	"time"
)

func TestCurlingServerScoresAndRejectsDuplicate(t *testing.T) {
	a := &App{db: M{"users": []M{{"id": "a", "role": "athlete", "firstName": "Анна"}}}, stateFile: filepath.Join(t.TempDir(), "state.json")}
	user := M{"id": "a", "role": "athlete"}
	call := func(path string, data M) {
		r := httptest.NewRequest("POST", path, nil)
		a.curlingAction(&Request{Request: r, W: httptest.NewRecorder(), Path: path, User: user, Input: data})
	}
	call("/api/curling/start", M{})
	for i := 0; i < 5; i++ {
		round := obj(obj(a.db["curlingRounds"])["a"])
		round["updated"] = time.Now().Add(-time.Second).UnixMilli()
		stage := rows(round["stages"])[i]
		payload := M{"id": round["id"], "turn": i, "power": stage["aim"], "dx": num(stage["offset"]) - num(stage["curl"])}
		call("/api/curling/throw", payload)
		expectBookingError(t, 409, func() { call("/api/curling/throw", payload) })
	}
	score := obj(obj(a.db["curlingScores"])["a"])
	if num(score["score"]) != 500 || num(score["centers"]) != 5 {
		t.Fatalf("incorrect score: %v", score)
	}
	if a.curlingRank(user)["rank"] != 1 {
		t.Fatal("missing rating")
	}
}
func TestCurlingMiss(t *testing.T) {
	stage := curlingStages()[0]
	if points, _ := curlingGain(stage, 0, 0); points != 0 {
		t.Fatal("zero power should miss")
	}
}

func TestCurlingPersistence(t *testing.T) {
	dir := t.TempDir()
	path := filepath.Join(dir, "db.sqlite")
	store, err := openProfileStore(path)
	if err != nil {
		t.Fatal(err)
	}
	user := M{"id": "player", "role": "athlete", "name": "Анна"}
	if err = store.save(M{"users": []M{user}, "curlingScores": M{"player": M{"score": 375, "centers": 2}}}); err != nil {
		t.Fatal(err)
	}
	store.close()
	store, err = openProfileStore(path)
	if err != nil {
		t.Fatal(err)
	}
	defer store.close()
	state, err := store.load("")
	if err != nil {
		t.Fatal(err)
	}
	a := App{db: state}
	leaders := rows(a.curlingRank(user)["leaders"])
	if len(leaders) != 1 || num(leaders[0]["score"]) != 375 || num(leaders[0]["centers"]) != 2 {
		t.Fatal(leaders)
	}
}

func TestCurlingReachable(t *testing.T) {
	for i := 0; i < 100; i++ {
		for _, s := range curlingStages() {
			dx := num(s["offset"]) - num(s["curl"])
			if dx < -.30 || dx > .30 || num(s["aim"]) > 1 {
				t.Fatal(s)
			}
		}
	}
}

func TestCurlingUnlimitedAndCumulative(t *testing.T) {
	user := M{"id": "a", "role": "athlete"}
	a := &App{db: M{"users": []M{user}, "curlingScores": M{"a": M{"score": 375, "centers": 2}}}, stateFile: filepath.Join(t.TempDir(), "state.json")}
	call := func(path string, data M) {
		r := httptest.NewRequest("POST", path, nil)
		a.curlingAction(&Request{Request: r, W: httptest.NewRecorder(), Path: path, User: user, Input: data})
	}
	for n := 1; n <= 31; n++ {
		call("/api/curling/start", M{})
		for i := 0; i < 5; i++ {
			round := obj(obj(a.db["curlingRounds"])["a"])
			round["updated"] = time.Now().Add(-time.Second).UnixMilli()
			stage := rows(round["stages"])[i]
			call("/api/curling/throw", M{"id": round["id"], "turn": i, "power": stage["aim"], "dx": num(stage["offset"]) - num(stage["curl"])})
		}
		score := rows(a.curlingRank(user)["leaders"])[0]
		if num(score["score"]) != float64(375+500*n) || num(score["centers"]) != float64(2+5*n) {
			t.Fatal(n, score)
		}
	}
}

func TestCurlingGoldTarget(t *testing.T) {
	stage := M{"offset": .12, "aim": .8, "curl": .04, "radiusX": .12, "radiusY": .04,
		"gold": M{"offset": -.12, "aim": .68, "radiusX": .035, "radiusY": .035 / 3}}
	ratio := .68 / .8
	direction := (-.12 - .04*ratio*ratio) / ratio
	if score, _ := curlingGain(stage, .68, direction); score != 500 {
		t.Fatalf("gold score %d", score)
	}
	if score, _ := curlingGain(stage, .8, .08); score != 100 {
		t.Fatalf("normal score %d", score)
	}
}

func TestCurlingChallengeFromThrows(t *testing.T) {
	user := M{"id": "a", "role": "athlete"}
	a := App{db: M{"users": []M{user}, "curlingThrowCounts": M{"a": 5}}, stateFile: filepath.Join(t.TempDir(), "state.json")}
	call := func(path string, data M) {
		a.curlingAction(&Request{Request: httptest.NewRequest("POST", path, nil), W: httptest.NewRecorder(), Path: path, User: user, Input: data})
	}
	call("/api/curling/start", M{})
	for i := 0; i < 5; i++ {
		round := obj(obj(a.db["curlingRounds"])["a"])
		round["updated"] = time.Now().Add(-time.Second).UnixMilli()
		stage := rows(round["stages"])[i]
		power, dx := 0., 0.
		if i < 2 {
			power = num(stage["aim"])
			dx = num(stage["offset"]) - num(stage["curl"])
		}
		if i == 4 {
			gold := obj(stage["gold"])
			power = num(gold["aim"])
			ratio := power / num(stage["aim"])
			dx = num(gold["offset"])/ratio - num(stage["curl"])*ratio
		}
		call("/api/curling/throw", M{"id": round["id"], "turn": i, "power": power, "dx": dx})
	}
	r := a.athleteRewards(user, time.Now())
	if r["curlingBest"] != 700 || r["stars"] != 0 || r["rank"] != 0 {
		t.Fatal(r)
	}
}

func TestExpertSpinAndMode(t *testing.T) {
	user := M{"id": "a", "role": "athlete"}
	for _, mode := range []string{"easy", "medium", "expert"} {
		a := App{db: M{"users": []M{user}}, stateFile: filepath.Join(t.TempDir(), "state.json")}
		call := func(path string, data M) {
			a.curlingAction(&Request{Request: httptest.NewRequest("POST", path, nil), W: httptest.NewRecorder(), Path: path, User: user, Input: data})
		}
		call("/api/curling/start", M{"mode": mode})
		round := obj(obj(a.db["curlingRounds"])["a"])
		round["updated"] = time.Now().Add(-time.Second).UnixMilli()
		stage := rows(round["stages"])[0]
		if mode == "easy" && num(stage["curl"]) != 0 {
			t.Fatal(stage)
		}
		payload := M{"id": round["id"], "turn": 0, "dx": num(stage["offset"]) - num(stage["curl"]), "power": stage["aim"]}
		if mode == "expert" {
			if num(stage["aim"]) < .90 {
				t.Fatal(stage)
			}
			expectBookingError(t, 400, func() { call("/api/curling/throw", payload) })
			payload["spin"] = .09
			expectBookingError(t, 400, func() { call("/api/curling/throw", payload) })
			payload["spin"] = -num(stage["curl"])
			payload["dx"] = stage["offset"]
		}
		call("/api/curling/throw", payload)
		if num(obj(obj(a.db["curlingRounds"])["a"])["score"]) != 100 {
			t.Fatal(mode)
		}
	}
}
