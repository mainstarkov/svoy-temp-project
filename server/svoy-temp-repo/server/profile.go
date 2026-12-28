package main

import (
	"bytes"
	"crypto/rand"
	"crypto/subtle"
	"encoding/base64"
	"encoding/binary"
	"encoding/hex"
	"reflect"
	"regexp"
	"strconv"
	"strings"
	"time"
	"unicode/utf16"

	"golang.org/x/crypto/scrypt"
)

func randomHex() string {
	var b [16]byte
	if _, err := rand.Read(b[:]); err != nil {
		panic(err)
	}
	return hex.EncodeToString(b[:])
}
func passwordMatches(password string, stored any) bool {
	items := vals(stored)
	if len(items) != 2 {
		return false
	}
	digest, err := hex.DecodeString(str(items[1]))
	if err != nil || len(digest) != 32 {
		return false
	}
	calculated, err := scrypt.Key([]byte(password), []byte(str(items[0])), 16384, 8, 1, 32)
	return err == nil && subtle.ConstantTimeCompare(digest, calculated) == 1
}
func incompleteCoach(user M) bool {
	if str(user["role"]) != "coach" || !truth(user["lineId"]) {
		return false
	}
	coach := obj(user["coach"])
	if coach["basicProfile"] == true && integer(user["birthYear"]) && truth(coach["place"]) && truth(coach["sport"]) && truth(coach["firstName"]) && truth(coach["lastName"]) {
		return false
	}
	for _, key := range []string{"firstName", "lastName", "sport", "specialty", "skills", "workHistory"} {
		if !truth(coach[key]) {
			return true
		}
	}
	return !truth(user["photo"]) || !integer(coach["years"])
}

// A saved basic profile grants app access, never marketplace visibility.
func marketplaceMissing(user M) string {
	c := obj(user["coach"])
	if !truth(user["lineId"]) || !integer(user["birthYear"]) || trim(c["firstName"]) == "" || trim(c["lastName"]) == "" {
		return "Укажите ФИО и год рождения"
	}
	if trim(c["sport"]) == "" {
		return "Выберите вид спорта"
	}
	if !truth(user["photo"]) {
		return "Добавьте фотографию лица"
	}
	if trim(c["specialty"]) == "" || trim(c["skills"]) == "" || trim(c["workHistory"]) == "" || !integer(c["years"]) {
		return "Заполните специализацию, навыки, стаж и места работы или обучения"
	}
	if trim(c["place"]) == "" || !integer(c["travel"]) {
		return "Укажите метро и радиус выезда"
	}
	if trim(c["certificates"]) == "" || len(coachCertificatePhotos(user)) == 0 {
		return "Опишите квалификацию и прикрепите грамоту или сертификат"
	}
	return ""
}
func reviewOf(user M) M {
	review := obj(user["review"])
	if review == nil {
		return M{"status": "draft", "version": 0}
	}
	if !truth(user["isDemo"]) && (review["status"] == "pending" || review["status"] == "approved") && (marketplaceMissing(user) != "" || user["marketplaceSubmitted"] != true) {
		return M{"status": "draft", "version": review["version"]}
	}
	return review
}
func published(user M) bool {
	return !truth(user["banned"]) && obj(user["coach"]) != nil && (truth(user["isDemo"]) || reviewOf(user)["status"] == "approved")
}

const maxCoachCertificatePhotos = 20

func coachCertificatePhotos(user M) []any {
	if stored, exists := user["certificatePhotos"]; exists {
		return vals(stored)
	}
	if photo := str(user["certificate"]); photo != "" {
		return []any{photo}
	}
	return nil
}

func validateTrainingPoint(value any) []float64 {
	if value == nil {
		return nil
	}
	coords, ok := value.([]any)
	if !ok || len(coords) != 2 {
		fail(400, "Укажите широту и долготу")
	}
	lat, latOK := coords[0].(float64)
	lon, lonOK := coords[1].(float64)
	if !latOK || !lonOK || !(lat >= -90 && lat <= 90 && lon >= -180 && lon <= 180) {
		fail(400, "Координаты вне допустимого диапазона")
	}
	return []float64{lat, lon}
}

func coachCard(user M) M {
	coach := copyMap(obj(user["coach"]))
	coach["id"] = user["id"]
	coach["hasPhoto"] = truth(user["photo"])
	coach["certificatePhotoCount"] = len(coachCertificatePhotos(user))
	coach["hasCertificate"] = len(coachCertificatePhotos(user)) > 0
	if truth(coach["trainingPoint"]) {
		coach["point"] = coach["trainingPoint"]
	}
	coach["lastSeen"] = user["lastSeen"]
	return coach
}
func (a *App) catalog() []M {
	coaches := []M{}
	type rating struct{ points, count int }
	ratings := map[string]rating{}
	for _, booking := range rows(a.db["bookings"]) {
		feedback := obj(booking["feedback"])
		stars := int(num(feedback["stars"]))
		if stars >= 1 && stars <= 5 {
			id := str(booking["coachId"])
			item := ratings[id]
			item.points += stars
			item.count++
			ratings[id] = item
		}
	}
	for _, user := range rows(a.db["users"]) {
		if published(user) {
			card := coachCard(user)
			if rating := ratings[str(user["id"])]; rating.count > 0 {
				card["rating"] = float64(rating.points) / float64(rating.count)
				card["ratingCount"] = rating.count
			}
			if truth(user["isDemo"]) {
				card["samplePhoto"] = "/coach-" + str(user["id"]) + ".jpg"
			}
			coaches = append(coaches, card)
		}
	}
	return coaches
}
func (a *App) landingStats() M {
	coaches, athletes := 0, 0
	for _, profile := range rows(a.db["users"]) {
		switch str(profile["role"]) {
		case "coach":
			if published(profile) {
				coaches++
			}
		case "athlete":
			athletes++
		}
	}
	return M{"coaches": coaches, "athletes": athletes}
}
func (a *App) sportTypes() []string {
	if a.store != nil {
		return a.store.sportNames()
	}
	items, seen := []string{}, map[string]bool{}
	for _, profile := range rows(a.db["users"]) {
		if sport := strings.TrimSpace(str(obj(profile["coach"])["sport"])); sport != "" && !seen[sport] {
			seen[sport] = true
			items = append(items, sport)
		}
	}
	return items
}
func (a *App) siblingProfile(user M) M {
	if !truth(user["lineId"]) {
		return nil
	}
	for _, sibling := range rows(a.db["users"]) {
		if str(sibling["lineId"]) == str(user["lineId"]) && str(sibling["role"]) != str(user["role"]) {
			return sibling
		}
	}
	return nil
}
func nameFields(user M) M {
	if coach := obj(user["coach"]); coach != nil {
		return coach
	}
	return user
}
func first(values ...any) any {
	for _, value := range values {
		if truth(value) {
			return value
		}
	}
	return nil
}
func (a *App) publicUser(user M) M {
	if user == nil {
		return nil
	}
	own, sibling := nameFields(user), a.siblingProfile(user)
	shared := nameFields(sibling)
	result := M{"id": user["id"], "profileNumber": user["profileNumber"], "name": user["name"], "role": user["role"], "needsCoachProfile": incompleteCoach(user),
		"needsAthleteProfile": truth(user["needsAthleteProfile"]), "hasCoachPhoto": str(user["role"]) == "coach" && truth(user["photo"]),
		"hasAthletePhoto": str(user["role"]) == "athlete" && truth(user["photo"])}
	if str(user["role"]) == "athlete" && str(user["birthDate"]) != "" {
		result["birthDate"] = user["birthDate"]
	}
	for _, key := range []string{"firstName", "lastName"} {
		if value := first(own[key], shared[key]); value != nil {
			result[key] = value
		}
	}
	if value := own["patronymic"]; value != nil {
		result["patronymic"] = value
	} else if value = shared["patronymic"]; value != nil {
		result["patronymic"] = value
	}
	for _, key := range []string{"goal", "preparation", "preferredMetro", "metroStops", "birthYear"} {
		if value, ok := user[key]; ok {
			result[key] = value
		}
	}
	return result
}
func imageMime(b []byte) string {
	switch {
	case len(b) >= 21 && string(b[:4]) == "RIFF" && string(b[8:12]) == "WEBP" && int(binary.LittleEndian.Uint32(b[4:8])) == len(b)-8:
		chunk := string(b[12:16])
		if chunk == "VP8 " || chunk == "VP8L" || chunk == "VP8X" {
			return "image/webp"
		}
	case len(b) >= 5 && bytes.Equal(b[:3], []byte{255, 216, 255}) && bytes.Equal(b[len(b)-2:], []byte{255, 217}):
		return "image/jpeg"
	}
	return ""
}
func validImage(value any, message string) string {
	data := privatePhoto(str(value), true)
	if data == nil {
		fail(400, message)
	}
	return base64.StdEncoding.EncodeToString(data)
}
func (a *App) replaceUser(updated M) {
	users := append([]M{}, rows(a.db["users"])...)
	for i, current := range users {
		if str(current["id"]) == str(updated["id"]) {
			users[i] = updated
			break
		}
	}
	next := copyMap(a.db)
	next["users"] = users
	a.save(next)
}
func utfLen(value string) int { return len(utf16.Encode([]rune(value))) }
func trim(value any) string   { return strings.TrimSpace(str(value)) }

var russianName = regexp.MustCompile(`^[А-Яа-яЁё]+(?:[ -][А-Яа-яЁё]+)*$`)

func dash(value string) bool { return value == "-" || value == "–" || value == "—" }
func setProfileYear(user, in M) {
	year, ok := in["birthYear"]
	if !ok && in["basicProfile"] != true {
		return
	}
	if !integer(year) || num(year) < 1900 || num(year) > float64(time.Now().In(moscow).Year()) {
		fail(400, "Проверьте год рождения")
	}
	if date := str(user["birthDate"]); len(date) >= 4 && date[:4] != strconv.Itoa(int(num(year))) {
		delete(user, "birthDate")
	}
	user["birthYear"] = year
}
func (a *App) updateAthlete(c *Request) {
	firstName, lastName, patronymic := trim(c.Input["firstName"]), trim(c.Input["lastName"]), trim(c.Input["patronymic"])
	if dash(patronymic) {
		patronymic = ""
	}
	if firstName == "" || lastName == "" || utfLen(firstName) > 60 || utfLen(lastName) > 60 || utfLen(patronymic) > 60 {
		fail(400, "Проверьте имя и фамилию")
	}
	updated := copyMap(c.User)
	setProfileYear(updated, c.Input)
	if raw, supplied := c.Input["birthDate"]; supplied {
		date := trim(raw)
		parsed, err := time.Parse(time.DateOnly, date)
		now := time.Now().UTC().Add(3 * time.Hour)
		if err != nil || parsed.Year() < 1900 || date > now.Format(time.DateOnly) {
			fail(400, "Проверьте дату рождения")
		}
		updated["birthDate"] = date
		updated["birthYear"] = parsed.Year()
	}
	goal, ok := c.Input["goal"].(string)
	if !ok {
		goal = str(updated["goal"])
	} else {
		goal = strings.TrimSpace(goal)
	}
	metro, ok := c.Input["preferredMetro"].(string)
	if !ok {
		metro = str(updated["preferredMetro"])
	}
	preparation := str(updated["preparation"])
	if supplied, ok := c.Input["preparation"].(string); ok {
		preparation = strings.TrimSpace(supplied)
	}
	if c.Input["basicProfile"] == true && metro == "" {
		fail(400, "Выберите метро")
	}
	if utfLen(goal) > 240 || utfLen(preparation) > 400 || metro != "" && !a.metro(metro) {
		fail(400, "Проверьте цель и станцию метро")
	}
	updated["firstName"], updated["lastName"], updated["patronymic"] = firstName, lastName, patronymic
	updated["metroStops"] = a.metroStops(c.Input, updated, "preferredMetro", metro, trim(c.Input["preferredMetroLine"]))
	updated["name"], updated["goal"], updated["preferredMetro"] = fullName(firstName, patronymic, lastName), goal, metro
	updated["preparation"] = preparation
	updated["needsAthleteProfile"] = false
	a.replaceUser(updated)
	c.json(M{"birthDate": updated["birthDate"]}, 200)
}
func fullName(parts ...string) string {
	present := make([]string, 0, len(parts))
	for _, part := range parts {
		if part != "" {
			present = append(present, part)
		}
	}
	return strings.Join(present, " ")
}

var sportNamePattern = regexp.MustCompile(`^[\p{L}\p{N} .,+()&/’'×№–—-]+$`)
var sportLetter = regexp.MustCompile(`\p{L}`)

func validSportName(s string) bool {
	return utfLen(s) <= 40 && !strings.EqualFold(s, "Другое") && sportNamePattern.MatchString(s) && sportLetter.MatchString(s)
}
func (a *App) updateCoach(c *Request) {
	in, user := c.Input, c.User
	previous := obj(user["coach"])
	basic := in["basicProfile"] == true
	flexible := basic || previous["basicProfile"] == true
	if basic {
		for _, k := range []string{"years", "travel", "price", "groupTraining", "workHistory", "certificates", "specialty", "skills", "experience"} {
			if _, ok := in[k]; !ok {
				in[k] = previous[k]
			}
		}
		if in["years"] == nil {
			in["years"] = 0
		}
		if in["travel"] == nil {
			in["travel"] = 0
		}
	}
	negotiable := flexible && in["price"] == nil
	if negotiable {
		in["price"] = 0
	}
	field := func(key string) string {
		if value, ok := in[key].(string); ok {
			return strings.TrimSpace(value)
		}
		return str(previous[key])
	}
	specialty, skills, experience := field("specialty"), field("skills"), field("experience")
	if (!flexible && (specialty == "" || skills == "")) || utfLen(specialty) > 80 || utfLen(skills) > 600 || utfLen(experience) > 600 {
		fail(400, "Укажите специализацию и навыки, опыт — до 600 символов")
	}
	sport, place, price, travel := trim(in["sport"]), str(in["place"]), num(in["price"]), num(in["travel"])
	point := a.locations[place]
	stationLine := trim(in["stationLine"])
	stops := a.metroStops(in, previous, "place", place, stationLine)
	if len(stops) > 0 {
		stationLine = str(stops[0]["line"])
	}
	if stationLine != "" {
		point = nil
		for _, station := range a.metroData {
			if len(station) > 3 && str(station[0]) == place && str(station[3]) == stationLine {
				point = []float64{num(station[1]), num(station[2])}
				break
			}
		}
	}
	if !validSportName(sport) || point == nil || !integer(in["price"]) || price < 0 || price > 100000 || !integer(in["travel"]) || travel < 0 || travel > 25 {
		fail(400, "Проверьте вид спорта, метро, цену и радиус")
	}
	firstName, lastName, patronymic := trim(in["firstName"]), trim(in["lastName"]), trim(in["patronymic"])
	if !russianName.MatchString(firstName) || !russianName.MatchString(lastName) || utfLen(firstName) > 60 || utfLen(lastName) > 60 {
		fail(400, "Проверьте имя и фамилию: используйте русские буквы")
	}
	if patronymic == "" || (!dash(patronymic) && !russianName.MatchString(patronymic)) || utfLen(patronymic) > 60 {
		fail(400, "Укажите отчество или поставьте прочерк")
	}
	if dash(patronymic) {
		patronymic = ""
	}
	work, certificates, years := trim(in["workHistory"]), trim(in["certificates"]), num(in["years"])
	if (!flexible && work == "") || utfLen(work) > 600 || utfLen(certificates) > 400 || !integer(in["years"]) || years < 0 || years > 80 {
		fail(400, "Проверьте стаж и места работы или обучения")
	}
	photo := in["photo"]
	if photo == nil {
		photo = user["photo"]
	}
	updated := copyMap(user)
	setProfileYear(updated, in)
	if !flexible || photo != nil && photo != "" {
		updated["photo"] = validImage(photo, "Добавьте корректную фотографию лица")
	}
	if additions, ok := in["certificatePhotosAppend"].([]any); ok {
		in["certificatePhotos"] = append(append([]any{}, coachCertificatePhotos(user)...), additions...)
	}
	if supplied, exists := in["certificatePhotos"]; exists {
		photos, ok := supplied.([]any)
		if !ok || len(photos) > maxCoachCertificatePhotos {
			fail(400, "Можно загрузить до 20 фотографий грамот")
		}
		updated["certificatePhotos"] = checkCertificatePhotos(photos, coachCertificatePhotos(user))
		delete(updated, "certificate")
	} else if truth(in["certificate"]) {
		updated["certificate"] = checkCertificatePhotos([]any{in["certificate"]}, coachCertificatePhotos(user))[0]
		delete(updated, "certificatePhotos")
	}
	name := fullName(firstName, patronymic, lastName)
	tags := previous["specializationTags"]
	if raw, ok := in["specializationTags"].(string); ok {
		clean := []string{}
		seen := map[string]bool{}
		for _, part := range strings.Split(raw, ",") {
			tag := strings.TrimSpace(part)
			key := strings.ToLower(tag)
			if tag == "" || seen[key] {
				continue
			}
			if utfLen(tag) > 32 || len(clean) >= 8 {
				fail(400, "Добавьте до восьми тегов по 32 символа")
			}
			seen[key] = true
			clean = append(clean, tag)
		}
		tags = clean
		if !flexible && (certificates == "" || len(coachCertificatePhotos(updated)) == 0) {
			fail(400, "Добавьте описание квалификации и хотя бы одну грамоту или сертификат")
		}
	}
	coach := M{"metroStops": stops, "specializationTags": tags, "id": user["id"], "name": name, "firstName": firstName, "lastName": lastName, "sport": sport, "place": place, "stationLine": stationLine, "point": point,
		"groupTraining": in["groupTraining"] == true, "price": price, "travel": travel, "experience": experience, "specialty": specialty, "skills": skills, "years": years, "workHistory": work, "certificates": certificates}
	if flexible {
		coach["basicProfile"] = true
	}
	if negotiable {
		delete(coach, "price")
		coach["negotiable"] = true
	}
	if location, supplied := in["trainingPoint"]; supplied {
		if location != nil {
			coach["trainingPoint"] = validateTrainingPoint(location)
		}
	} else if saved := previous["trainingPoint"]; saved != nil {
		coach["trainingPoint"] = saved
	}
	if patronymic != "" {
		coach["patronymic"] = patronymic
	}
	updated["name"], updated["coach"] = name, coach
	prior := reviewOf(user)
	if basic && (prior["status"] == "approved" || prior["status"] == "pending" || prior["status"] == "changes") {
		// Basic editing must never replace reviewed fields, images, prices or documents.
		clean := copyMap(previous)
		for _, key := range []string{"name", "firstName", "lastName", "patronymic", "sport", "place", "point", "metroStops", "stationLine"} {
			if v, ok := coach[key]; ok {
				clean[key] = v
			} else {
				delete(clean, key)
			}
		}
		if num(updated["birthYear"]) == num(user["birthYear"]) && firstName == str(previous["firstName"]) && lastName == str(previous["lastName"]) && patronymic == str(previous["patronymic"]) && sport == str(previous["sport"]) && place == str(previous["place"]) && stationLine == str(previous["stationLine"]) && reflect.DeepEqual(stops, rows(previous["metroStops"])) {
			c.json(M{"unchanged": true}, 200)
			return
		}
		if place != str(previous["place"]) || stationLine != str(previous["stationLine"]) {
			delete(clean, "trainingPoint")
		}
		year := updated["birthYear"]
		updated = copyMap(user)
		updated["birthYear"], updated["name"], updated["coach"] = year, name, clean
		if prior["status"] == "changes" {
			a.replaceUser(updated)
			c.json(M{}, 200)
			return
		}
		basic = false
	}
	status := "draft"
	submitted := !basic
	if prior["status"] == "archived" {
		if submitted {
			fail(403, "Анкета в архиве. Обратитесь в поддержку")
		}
		status = "archived"
		submitted = false
	} else if submitted {
		if missing := marketplaceMissing(updated); missing != "" {
			fail(400, missing)
		}
		a.requireCoachPhone(updated, c)
		status = "pending"
	}
	updated["marketplaceSubmitted"] = submitted
	updated["review"] = M{"status": status, "version": num(prior["version"]) + 1}
	a.replaceUser(updated)
	c.json(M{}, 200)
}

var moscow = time.FixedZone("MSK", 3*60*60)

func statsDate(t time.Time) string { return t.In(moscow).Format("2006-01-02") }
func (a *App) coachStats(user M) M {
	now := time.Now()
	views := obj(obj(a.db["profileViews"])[str(user["id"])])
	viewers := map[string]bool{}
	days := make([]M, 7)
	report := make([]M, 30)
	counts := obj(obj(a.db["profileViewCounts"])[str(user["id"])])
	month, lifetime := map[string]bool{}, map[string]bool{}
	for _, items := range views {
		for _, viewer := range vals(items) {
			lifetime[str(viewer)] = true
		}
	}
	past, upcoming := 0, 0
	trainings := map[string]int{}
	groups := map[int64]bool{}
	for _, booking := range a.listBookings(user) {
		if str(booking["status"]) != "confirmed" {
			continue
		}
		t, err := time.Parse(time.RFC3339, str(booking["time"]))
		if err != nil {
			continue
		}
		if booking["group"] == true {
			if groups[t.Unix()] {
				continue
			}
			groups[t.Unix()] = true
		}
		if t.After(now) {
			upcoming++
		} else {
			past++
			trainings[statsDate(t)]++
		}
	}
	for i := range days {
		day := statsDate(now.AddDate(0, 0, i-6))
		items := vals(views[day])
		for _, viewer := range items {
			viewers[str(viewer)] = true
		}
		days[i] = M{"day": day, "views": len(items), "trainings": trainings[day]}
	}
	for i := range report {
		day := statsDate(now.In(moscow).AddDate(0, 0, i-29))
		items := vals(views[day])
		for _, viewer := range items {
			month[str(viewer)] = true
		}
		count := int(num(counts[day]))
		if count < len(items) {
			count = len(items)
		}
		report[i] = M{"day": day, "views": count, "trainings": trainings[day]}
	}
	year := make([]M, 365)
	for i := range year {
		day := statsDate(now.In(moscow).AddDate(0, 0, i-364))
		year[i] = M{"day": day, "views": max(len(vals(views[day])), int(num(counts[day]))), "trainings": trainings[day]}
	}
	return M{"yearDays": year, "viewers": len(viewers), "past": past, "upcoming": upcoming, "days": days, "reportDays": report, "monthViewers": len(month), "lifetimeViewers": len(lifetime)}
}

var visitorPattern = regexp.MustCompile(`^[a-f0-9]{32}$`)

func (c *Request) visitor() string {
	browser := c.cookie("svoy_visitor")
	if !visitorPattern.MatchString(browser) {
		browser = randomHex()
		c.setCookie("svoy_visitor", browser, "/", 2592000, false)
	}
	return "guest:" + browser
}
func (a *App) profileView(c *Request) {
	if c.Header.Get("Origin") != c.Origin {
		fail(403, "Запрос с другого сайта")
	}
	coach := a.userByID(str(c.Input["id"]))
	if c.Coach || !published(coach) || str(coach["lineId"]) == str(c.Access["lineId"]) {
		c.json(M{}, 200)
		return
	}
	browser := c.visitor()
	viewer := browser
	if truth(c.User["lineId"]) {
		viewer = str(c.User["id"])
	}
	profiles := copyMap(obj(a.db["profileViews"]))
	coachID := str(coach["id"])
	all := obj(profiles[coachID])
	recent := M{}
	today := statsDate(time.Now())
	previousUnique := len(vals(all[today]))
	for day, list := range all {
		if viewer == browser {
			recent[day] = list
			continue
		}
		seen := map[string]bool{}
		deduped := make([]string, 0, len(vals(list)))
		for _, item := range vals(list) {
			value := str(item)
			if value == browser {
				value = viewer
			}
			if !seen[value] {
				seen[value] = true
				deduped = append(deduped, value)
			}
		}
		recent[day] = deduped
	}
	found := false
	for _, item := range vals(recent[today]) {
		if str(item) == viewer {
			found = true
			break
		}
	}
	if !found {
		if len(vals(recent[today])) >= 10000 {
			fail(429, "Достигнут дневной лимит учёта просмотров")
		}
		recent[today] = append(append([]any{}, vals(recent[today])...), viewer)
	}
	profiles[coachID] = recent
	totals := copyMap(obj(a.db["profileViewCounts"]))
	counts := copyMap(obj(totals[coachID]))
	counts[today] = max(int(num(counts[today])), previousUnique) + 1
	totals[coachID] = counts
	next := copyMap(a.db)
	next["profileViews"] = profiles
	next["profileViewCounts"] = totals
	a.save(next)
	c.json(M{}, 200)
}
