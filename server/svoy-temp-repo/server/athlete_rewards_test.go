package main

import (
	"path/filepath"
	"testing"
	"time"
)

func TestAthleteRewardsCountCompletedVisits(t *testing.T) {
	now := time.Date(2026, 12, 16, 10, 0, 0, 0, time.UTC)
	completed := func(id string, ago time.Duration) M {
		return M{"athleteId": id, "status": "confirmed",
			"checkedAt":  now.Add(-ago - 2*time.Hour).UnixMilli(),
			"finishedAt": now.Add(-ago).UnixMilli()}
	}
	app := &App{stateFile: filepath.Join(t.TempDir(), "state.json"), db: M{
		"users": []M{{"id": "a", "role": "athlete"}, {"id": "b", "role": "athlete"}},
		"bookings": []M{
			completed("a", time.Hour), completed("a", 9*24*time.Hour),
			completed("b", 2*time.Hour),
			{"athleteId": "a", "status": "confirmed"},
			{"athleteId": "a", "status": "cancelled", "checkedAt": now.Add(-3 * time.Hour).UnixMilli()},
		},
	}}
	result := app.athleteRewards(M{"id": "a"}, now)
	if result["rank"] != 1 || result["stars"] != 20 || result["weeklyTrainings"] != 1 {
		t.Fatalf("unexpected rewards: %v", result)
	}
}

func TestWeeklyCurlingChest(t *testing.T) {
	now := time.Date(2026, 12, 20, 20, 59, 0, 0, time.UTC)
	user := M{"id": "a", "role": "athlete"}
	best := M{rewardWeek(now): 699}
	app := App{stateFile: filepath.Join(t.TempDir(), "state.json"), db: M{"users": []M{user}, "curlingScores": M{"a": M{"weeklyBest": best}}}}
	check := func(at time.Time, stars, b int, chest bool) {
		t.Helper()
		r := app.athleteRewards(user, at)
		if r["stars"] != stars || r["curlingBest"] != b || r["chestEarned"] != chest {
			t.Fatal(r)
		}
		if stars > 0 && (r["rank"] != 1 || rows(r["leaders"])[0]["stars"] != stars) {
			t.Fatal(r)
		}
	}
	check(now, 0, 699, false)
	best[rewardWeek(now)] = 700
	check(now, 0, 700, false)
	claim := func(kind string, at time.Time) {
		app.claimReward(user, M{"kind": kind, "date": at.In(moscow).Format("2006-01-02")}, at)
	}
	expectBookingError(t, 409, func() { claim("chest", now) })
	claim("game", now)
	claim("game", now)
	check(now, 10, 700, false)
	for i := 1; i <= 3; i++ {
		end := now.Add(-time.Duration(i) * 24 * time.Hour)
		app.db["bookings"] = append(rows(app.db["bookings"]), M{"athleteId": "a", "status": "confirmed", "checkedAt": end.Add(-time.Hour).UnixMilli(), "finishedAt": end.UnixMilli()})
	}
	check(now, 40, 700, true)
	claim("chest", now)
	check(now, 140, 700, true)
	best[rewardWeek(now)] = 900
	check(now, 140, 900, true)
	monday := now.Add(time.Minute)
	check(monday, 140, 0, false)
	best[rewardWeek(monday)] = 750
	claim("game", monday)
	check(monday, 150, 750, false)
}

func TestEventPeriodsAndCenterRanking(t *testing.T) {
	now := time.Date(2026, 12, 31, 20, 59, 0, 0, time.UTC)
	a := M{"id": "a", "role": "athlete"}
	b := M{"id": "b", "role": "athlete"}
	record := M{"rounds": 3, "centers": 9}
	app := App{stateFile: filepath.Join(t.TempDir(), "state.json"), db: M{"users": []M{a, b}, "curlingScores": M{"a": M{"score": 1200, "centers": 10, "daily": M{"2026-12-31": record}}, "b": M{"score": 1400, "centers": 7}}}}
	ranks := app.curlingRank(a)
	if ranks["centerRank"] != 1 || ranks["rank"] != 2 || !truth(rows(ranks["centerLeaders"])[0]["you"]) || truth(rows(ranks["leaders"])[0]["you"]) {
		t.Fatal(ranks)
	}
	claim := func(kind string) { app.claimReward(a, M{"kind": kind, "date": "2026-12-31"}, now) }
	claim("round")
	expectBookingError(t, 409, func() { claim("centers") })
	if app.athleteRewards(a, now)["stars"] != 2 {
		t.Fatal("round")
	}
	record["centers"] = 10
	claim("centers")
	for i := 1; i <= 16; i++ {
		end := now.AddDate(0, 0, -i)
		app.db["bookings"] = append(rows(app.db["bookings"]), M{"athleteId": "a", "checkedAt": end.Add(-time.Hour).UnixMilli(), "finishedAt": end.UnixMilli(), "status": "confirmed"})
		if i == 15 {
			claim("month")
		}
		expected := i*10 + 7
		if i >= 15 {
			expected += 200
		}
		if r := app.athleteRewards(a, now); r["stars"] != expected || r["monthTrainings"] != i {
			t.Fatal(r)
		}
	}
	r := app.athleteRewards(a, now.Add(time.Minute))
	if r["stars"] != 367 || r["monthTrainings"] != 0 || num(r["todayCenters"]) != 0 || num(r["todayRounds"]) != 0 {
		t.Fatal(r)
	}
}

func TestClaimAfterReopen(t *testing.T) {
	path := filepath.Join(t.TempDir(), "db.sqlite")
	store, err := openProfileStore(path)
	if err != nil {
		t.Fatal(err)
	}
	user := M{"id": "a", "role": "athlete", "name": "Анна"}
	now := time.Now()
	day := now.In(moscow).Format("2006-01-02")
	a := App{store: store, db: M{"users": []M{user}, "curlingScores": M{"a": M{"daily": M{day: M{"rounds": 1}}}}}}
	input := M{"kind": "round", "date": day, "stars": 999}
	expectBookingError(t, 409, func() { a.claimReward(user, M{"kind": "round", "date": "2000-01-01"}, now) })
	a.claimReward(user, input, now)
	store.close()
	store, err = openProfileStore(path)
	if err != nil {
		t.Fatal(err)
	}
	defer store.close()
	saved, err := store.load("")
	if err != nil {
		t.Fatal(err)
	}
	reopened := App{store: store, db: saved}
	r := reopened.claimReward(user, input, now)
	if r["stars"] != roundStars || !truth(obj(r["claimed"])["round"]) {
		t.Fatal(r)
	}
}
