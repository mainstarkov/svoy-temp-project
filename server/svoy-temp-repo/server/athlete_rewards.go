package main

import (
	"sort"
	"time"
)

const starsPerTraining = 10
const weeklyTrainingGoal = 3

const curlingTarget = 700
const challengeStars = 10
const chestStars = 100
const roundStars = 2
const centerStars = 5
const monthStars = 200

func rewardWeek(at time.Time) string {
	local := at.In(moscow)
	return local.AddDate(0, 0, -(int(local.Weekday())+6)%7).Format("2006-01-02")
}

func (a *App) athleteRewards(user M, now time.Time) M {
	week := rewardWeek(now)
	scores := obj(a.db["curlingScores"])
	trainings := make(map[string]map[string]int)
	athletes := make(map[string]bool)
	for _, profile := range rows(a.db["users"]) {
		if profile["role"] == "athlete" {
			athletes[str(profile["id"])] = true
		}
	}
	counts := make(map[string]int)
	ownID := str(user["id"])
	weekly := 0
	day := now.In(moscow).Format("2006-01-02")
	month := day[:7]
	months := make(map[string]map[string]int)
	for _, booking := range rows(a.db["bookings"]) {
		id := str(booking["athleteId"])
		if !athletes[id] {
			continue
		}
		lesson := lessonState(booking, now.UnixMilli())
		if !truth(lesson["finished"]) {
			continue
		}
		counts[id] += starsPerTraining
		end := time.UnixMilli(int64(num(lesson["endAt"])))
		key := rewardWeek(end)
		if months[id] == nil {
			months[id] = map[string]int{}
		}
		period := end.In(moscow).Format("2006-01")
		months[id][period]++
		if trainings[id] == nil {
			trainings[id] = map[string]int{}
		}
		trainings[id][key]++
		if id == ownID && key == week {
			weekly++
		}
	}
	history := obj(a.db["rewardClaims"])
	for id := range athletes {
		for _, value := range obj(history[id]) {
			counts[id] += int(num(value))
		}
	}
	best := int(num(obj(obj(scores[ownID])["weeklyBest"])[week]))
	claimed := M{}
	for kind, key := range claimKeys(now) {
		claimed[kind] = num(obj(history[ownID])[key]) > 0
	}

	ids := make([]string, 0, len(counts))
	for id := range counts {
		ids = append(ids, id)
	}
	sort.Slice(ids, func(i, j int) bool {
		if counts[ids[i]] == counts[ids[j]] {
			return ids[i] < ids[j]
		}
		return counts[ids[i]] > counts[ids[j]]
	})
	leaders := []M{}
	ownRank, rank, previous := 0, 0, 0
	for index, id := range ids {
		count := counts[id]
		if count != previous {
			rank = index + 1
			previous = count
		}
		if id == ownID {
			ownRank = rank
		}
		leaders = append(leaders, M{"rank": rank, "stars": count, "you": id == ownID})
	}
	today := obj(obj(obj(scores[ownID])["daily"])[day])
	return M{
		"claimed": claimed, "eventDate": day, "todayRounds": num(today["rounds"]), "todayCenters": num(today["centers"]), "monthTrainings": months[ownID][month],
		"stars": counts[ownID], "rank": ownRank,
		"curlingBest": best, "chestEarned": best >= curlingTarget && weekly >= weeklyTrainingGoal,
		"weeklyTrainings": weekly, "weeklyGoal": weeklyTrainingGoal, "leaders": leaders,
	}
}

func claimKeys(now time.Time) map[string]string {
	day := now.In(moscow).Format("2006-01-02")
	return map[string]string{"round": "round/" + day, "centers": "centers/" + day, "game": "game/" + rewardWeek(now), "chest": "chest/" + rewardWeek(now), "month": "month/" + day[:7]}
}

func (a *App) claimReward(user, input M, now time.Time) M {
	id := str(user["id"])
	if id == "" || user["role"] != "athlete" {
		fail(403, "Нужен профиль спортсмена")
	}
	kind := str(input["kind"])
	key := claimKeys(now)[kind]
	if key == "" || str(input["date"]) != now.In(moscow).Format("2006-01-02") {
		fail(409, "Обновите задания")
	}
	all := copyMap(obj(a.db["rewardClaims"]))
	mine := copyMap(obj(all[id]))
	if mine[key] != nil {
		return a.athleteRewards(user, now)
	}
	progress := a.athleteRewards(user, now)
	amount := 0
	switch {
	case kind == "round" && num(progress["todayRounds"]) >= 1:
		amount = roundStars
	case kind == "centers" && num(progress["todayCenters"]) >= 10:
		amount = centerStars
	case kind == "game" && num(progress["curlingBest"]) >= curlingTarget:
		amount = challengeStars
	case kind == "chest" && truth(progress["chestEarned"]):
		amount = chestStars
	case kind == "month" && num(progress["monthTrainings"]) >= 15:
		amount = monthStars
	default:
		fail(409, "Сначала выполните задание")
	}
	mine[key] = amount
	all[id] = mine
	next := copyMap(a.db)
	next["rewardClaims"] = all
	a.save(next)
	return a.athleteRewards(user, now)
}
