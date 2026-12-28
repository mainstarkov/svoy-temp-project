package main

import (
	"crypto/rand"
	"math"
	"net/http"
	"sort"
	"strings"
	"time"
)

const curlingThrows = 5

func curlingStages() []M {
	var random [3 * curlingThrows]byte
	if _, err := rand.Read(random[:]); err != nil {
		panic(err)
	}
	stages := make([]M, curlingThrows)
	for i := range stages {
		direction := 1.0
		if random[i]&1 == 0 {
			direction = -1
		}
		offset := direction * (.055 + float64(i)*.027 + float64(random[i]%7)*.004)
		curl := direction * (.025 + float64(i)*.012)
		if i >= 2 && random[i+curlingThrows]&1 != 0 {
			curl = -curl
		}
		aim := .675 + float64(i)*.045 + (float64(random[i+2*curlingThrows])/255-.5)*.04
		stages[i] = M{"offset": offset, "aim": aim, "curl": curl,
			"radiusX": .18 - float64(i)*.02, "radiusY": .060 - float64(i)*.006, "duration": 1250 - i*112}
	}
	return stages
}

func curlingGain(stage M, power, dx float64) (int, bool) {
	aim := num(stage["aim"])
	ratio := power / aim
	x := dx*ratio + num(stage["curl"])*ratio*ratio
	if gold := obj(stage["gold"]); gold != nil {
		goldDistance := math.Hypot((x-num(gold["offset"]))/num(gold["radiusX"]), (.40*(power-num(gold["aim"])))/num(gold["radiusY"]))
		if goldDistance <= 1 {
			return 500, true
		}
	}
	distance := math.Hypot((x-num(stage["offset"]))/num(stage["radiusX"]), (.40*(power-aim))/num(stage["radiusY"]))
	switch {
	case distance <= .19:
		return 100, true
	case distance <= .42:
		return 75, false
	case distance <= .70:
		return 50, false
	case distance <= 1:
		return 25, false
	default:
		return 0, false
	}
}

func curlingNumeric(value any) bool {
	switch value.(type) {
	case float64, int, int64:
		n := num(value)
		return !math.IsNaN(n) && !math.IsInf(n, 0)
	}
	return false
}

func (a *App) curlingRank(user M) M {
	scores := obj(a.db["curlingScores"])
	players := make([]M, 0, len(scores))
	for _, profile := range rows(a.db["users"]) {
		id := str(profile["id"])
		score := obj(scores[id])
		if profile["role"] != "athlete" || score == nil || truth(profile["banned"]) {
			continue
		}
		name := str(profile["firstName"])
		if name == "" {
			parts := strings.Fields(str(profile["name"]))
			if len(parts) > 0 {
				name = parts[0]
			}
		}
		if name == "" {
			name = "Спортсмен"
		}
		players = append(players, M{"id": id, "name": name, "score": num(score["score"]), "centers": num(score["centers"]), "you": id == str(user["id"])})
	}
	byScore := curlingTable(players, "score", "centers")
	byCenters := curlingTable(players, "centers", "score")
	byScore["centerLeaders"] = byCenters["leaders"]
	byScore["centerRank"] = byCenters["rank"]
	return byScore
}

func curlingTable(players []M, primary, second string) M {
	sort.Slice(players, func(i, j int) bool {
		for _, field := range []string{primary, second} {
			if num(players[i][field]) != num(players[j][field]) {
				return num(players[i][field]) > num(players[j][field])
			}
		}
		return str(players[i]["id"]) < str(players[j]["id"])
	})
	leaders := []M{}
	ownRank := 0
	for i, player := range players {
		if primary == "centers" && num(player["centers"]) == 0 {
			break
		}
		p := copyMap(player)
		p["rank"] = i + 1
		delete(p, "id")
		if truth(p["you"]) {
			ownRank = i + 1
		}
		if i < 100 || truth(p["you"]) {
			leaders = append(leaders, p)
		}
	}
	return M{"leaders": leaders, "rank": ownRank}
}

func (a *App) curlingAction(c *Request) {
	if c.User == nil || str(c.User["role"]) != "athlete" {
		fail(http.StatusForbidden, "Войдите как спортсмен")
	}
	id := str(c.User["id"])
	now := time.Now()
	rounds := copyMap(obj(a.db["curlingRounds"]))
	old := obj(rounds[id])
	next := copyMap(a.db)
	switch c.Path {
	case "/api/curling/start":
		if old != nil && int(num(old["turn"])) < curlingThrows && now.UnixMilli()-int64(num(old["updated"])) < 2000 {
			fail(429, "Подождите немного")
		}
		mode := str(c.Input["mode"])
		if mode == "" {
			mode = "medium"
		}
		if mode != "easy" && mode != "medium" && mode != "expert" {
			fail(400, "Неизвестный режим")
		}
		stages := curlingStages()
		for i, stage := range stages {
			switch mode {
			case "easy":
				stage["aim"] = .72 + .032*float64(i)
				stage["curl"] = 0
				stage["duration"] = 1800
			case "medium":
				stage["aim"] = num(stage["aim"]) + .05
			case "expert":
				stage["aim"] = .90 + .014*float64(i)
				stage["radiusX"] = .086 - .006*float64(i)
				stage["radiusY"] = .025 - .002*float64(i)
				stage["duration"] = 880 - i*62
			}
		}
		completed := int64(num(obj(a.db["curlingThrowCounts"])[id]))
		for i, stage := range stages {
			if (completed+int64(i)+1)%10 == 0 {
				stage["gold"] = M{"offset": -num(stage["offset"]), "aim": .985,
					"radiusX": .035, "radiusY": .035 * num(stage["radiusY"]) / num(stage["radiusX"])}
			}
		}
		round := M{"mode": mode, "id": randomHex(), "stages": stages, "turn": 0, "score": 0, "centers": 0, "updated": now.UnixMilli()}
		rounds[id] = round
		next["curlingRounds"] = rounds
		a.save(next)
		c.json(M{"mode": mode, "id": round["id"], "stages": stages, "lifetime": num(obj(obj(a.db["curlingScores"])[id])["score"])}, 200)
	case "/api/curling/throw":
		if old == nil || str(old["id"]) != str(c.Input["id"]) || now.UnixMilli()-int64(num(old["updated"])) > 15*60*1000 {
			fail(409, "Начните новую партию")
		}
		turn := int(num(old["turn"]))
		if turn >= curlingThrows || !integer(c.Input["turn"]) || num(c.Input["turn"]) != float64(turn) {
			fail(409, "Бросок уже учтён")
		}
		if now.UnixMilli()-int64(num(old["updated"])) < 650 {
			fail(429, "Подождите окончания броска")
		}
		if !curlingNumeric(c.Input["power"]) || !curlingNumeric(c.Input["dx"]) {
			fail(400, "Некорректный бросок")
		}
		power, dx := num(c.Input["power"]), num(c.Input["dx"])
		if power < 0 || power > 1 || math.Abs(dx) > .30 {
			fail(400, "Некорректная сила или направление")
		}
		stages := rows(old["stages"])
		if len(stages) != curlingThrows {
			fail(409, "Начните новую партию")
		}
		stage := stages[turn]
		if old["mode"] == "expert" {
			spin := num(c.Input["spin"])
			if !curlingNumeric(c.Input["spin"]) || math.Abs(spin) > .08 {
				fail(400, "Выберите подкрутку")
			}
			stage = copyMap(stage)
			stage["curl"] = num(stage["curl"]) + spin
		}
		gain, center := curlingGain(stage, power, dx)
		counts := copyMap(obj(a.db["curlingThrowCounts"]))
		counts[id] = int64(num(counts[id])) + 1
		next["curlingThrowCounts"] = counts
		round := copyMap(old)
		total := int(num(old["score"])) + gain
		centers := int(num(old["centers"]))
		if center {
			centers++
		}
		round["score"], round["centers"], round["turn"], round["updated"] = total, centers, turn+1, now.UnixMilli()
		rounds[id] = round
		next["curlingRounds"] = rounds
		scores := copyMap(obj(a.db["curlingScores"]))
		previous := obj(scores[id])
		lifetime := int64(num(previous["score"]))
		bonus := 0
		if turn+1 == curlingThrows {
			lifetime += int64(total)
			best := copyMap(obj(previous["weeklyBest"]))
			week := rewardWeek(now)
			if total >= curlingTarget && num(best[week]) < curlingTarget {
				bonus = challengeStars
			}
			if total > int(num(best[week])) {
				best[week] = total
			}
			day := now.In(moscow).Format("2006-01-02")
			daily := copyMap(obj(previous["daily"]))
			record := obj(daily[day])
			before := int(num(record["centers"]))
			roundsToday := int(num(record["rounds"])) + 1
			if roundsToday == 1 {
				bonus += roundStars
			}
			if before < 10 && before+centers >= 10 {
				bonus += centerStars
			}
			daily[day] = M{"centers": before + centers, "rounds": roundsToday}
			scores[id] = M{"daily": daily, "weeklyBest": best, "score": lifetime, "centers": int64(num(previous["centers"])) + int64(centers)}
			next["curlingScores"] = scores
		}
		a.save(next)
		c.json(M{"availableBonus": bonus, "lifetime": lifetime, "gain": gain, "score": total, "centers": centers, "turn": turn + 1, "finished": turn+1 == curlingThrows}, 200)
	}
}
