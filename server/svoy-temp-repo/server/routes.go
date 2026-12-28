package main

import (
	"crypto/hmac"
	"crypto/sha256"
	"encoding/hex"
	"net/http"
	"net/url"
	"os"
	"path/filepath"
	"regexp"
	"strconv"
	"strings"
	"time"
)

func (c *Request) role() string {
	if c.Coach {
		return "coach"
	}
	return "athlete"
}
func (c *Request) sessionName() string {
	if c.Coach {
		return "aspart_coach"
	}
	return "aspart"
}
func (c *Request) flowName() string {
	if c.Coach {
		return "aspart_coach_flow"
	}
	return "aspart_flow"
}
func accessIdentity(identity M) M {
	name := fullName(str(identity["firstName"]), str(identity["lastName"]))
	if name == "" {
		name = "Пользователь"
	}
	return M{"lineId": identity["id"], "adminEmailUntil": identity["adminEmailUntil"], "name": name, "createdAt": identity["createdAt"], "firstName": identity["firstName"], "lastName": identity["lastName"]}
}
func (a *App) profiles(lineID string) []M {
	result := []M{}
	if lineID == "" {
		return result
	}
	for _, user := range rows(a.db["users"]) {
		if str(user["lineId"]) == lineID {
			result = append(result, user)
		}
	}
	return result
}
func (a *App) profileFor(lineID, role string) M {
	for _, profile := range a.profiles(lineID) {
		if str(profile["role"]) == role {
			return profile
		}
	}
	return nil
}
func (a *App) signIn(c *Request, access M) {
	if a.accountBanned(str(access["lineId"])) {
		fail(403, "Этот аккаунт заблокирован")
	}
	delete(a.sessions, c.Token)
	if len(a.sessions) >= 50000 {
		now := float64(nowMS())
		for key, item := range a.sessions {
			if num(item["expires"]) <= now {
				delete(a.sessions, key)
			}
		}
		if len(a.sessions) >= 50000 {
			fail(429, "Попробуйте немного позже")
		}
	}
	if created := str(access["createdAt"]); created != "" {
		profiles := rows(a.db["users"])
		var updated []M
		for i, profile := range profiles {
			if profile["lineId"] != access["lineId"] || truth(profile["createdAt"]) {
				continue
			}
			if updated == nil {
				updated = append([]M{}, profiles...)
			}
			updated[i] = copyMap(profile)
			updated[i]["createdAt"] = created
		}
		if updated != nil {
			next := copyMap(a.db)
			next["users"] = updated
			a.save(next)
		}
	}
	c.Token = id()
	stored := copyMap(access)
	// A site session must remain tied to the exact account session that
	// created it. Store only a digest, never the account cookie itself.
	if truth(access["lineId"]) {
		accountToken := c.cookie("line_session")
		if !lineSessionPattern.MatchString(accountToken) {
			fail(401, "Сначала войдите в аккаунт")
		}
		stored["accountSessionBinding"] = accountSessionBinding(accountToken)
	}
	stored["role"] = c.role()
	stored["expires"] = time.Now().Add(30 * 24 * time.Hour).UnixMilli()
	a.sessions[c.Token] = stored
	c.setCookie(c.sessionName(), c.Token, "/", 0, true)
}

func accountSessionBinding(token string) string {
	digest := sha256.Sum256([]byte(token))
	return hex.EncodeToString(digest[:])
}
func (a *App) getSession(c *Request) M {
	session := a.sessions[c.Token]
	if session == nil {
		return nil
	}
	if num(session["expires"]) <= float64(nowMS()) {
		delete(a.sessions, c.Token)
		return nil
	}
	if str(session["role"]) != c.role() {
		return nil
	}
	if a.requireAccountBinding && truth(session["lineId"]) && str(session["accountSessionBinding"]) == "" {
		delete(a.sessions, c.Token)
		return nil
	}
	if truth(obj(a.db["deletedAccounts"])[str(session["lineId"])]) ||
		(str(session["userId"]) != "" && a.userByID(str(session["userId"])) == nil) {
		delete(a.sessions, c.Token)
		return nil
	}
	return session
}
func rolesOf(profiles []M) []string {
	roles := make([]string, 0, len(profiles))
	for _, item := range profiles {
		roles = append(roles, str(item["role"]))
	}
	return roles
}
func (a *App) route(c *Request) {
	c.Token = c.cookie(c.sessionName())
	lineToken := c.cookie("line_session")
	adminSurface := c.adminSurface()
	if c.Path == "/api/logout" && c.Method == "POST" {
		a.logout(c, lineToken)
		return
	}
	var identity M
	var identityErr error
	if c.Path == "/auth/profiles" && (c.Method == "GET" || c.Method == "POST") || c.Path == "/auth/finish" && c.Method == "GET" {
		identity, identityErr = a.accountIdentity(c.Context(), lineToken, adminSurface, c.Coach)
	}
	a.mu.Lock()
	locked := true
	defer func() {
		if locked {
			a.mu.Unlock()
		}
	}()
	c.Access = a.getSession(c)
	// Validate the upstream account session on every request that uses an
	// account-backed site session. Revoked or substituted account cookies
	// cannot continue using an otherwise unexpired site cookie.
	if binding := str(c.Access["accountSessionBinding"]); binding != "" {
		if !lineSessionPattern.MatchString(lineToken) || !hmac.Equal([]byte(binding), []byte(accountSessionBinding(lineToken))) {
			c.Access = nil
		} else {
			identityID := str(c.Access["lineId"])
			a.mu.Unlock()
			locked = false
			identity, identityErr = a.accountIdentity(c.Context(), lineToken, adminSurface, c.Coach)
			a.mu.Lock()
			locked = true
			// The site session can have been deleted while auth was queried.
			c.Access = a.getSession(c)
			if identityErr != nil {
				fail(503, "Проверка входа временно недоступна")
			}
			if c.Access == nil || str(c.Access["accountSessionBinding"]) != binding ||
				str(identity["id"]) != identityID || str(c.Access["lineId"]) != identityID {
				delete(a.sessions, c.Token)
				c.Access = nil
			} else if adminSurface {
				c.Access["adminEmailUntil"] = identity["adminEmailUntil"]
			}
		}
	}
	if adminSurface && num(c.Access["adminEmailUntil"]) <= float64(nowMS()) {
		c.Access = nil
	}
	if lineToken != "" && c.Path == "/api/state" && c.Method == "GET" && (identity == nil || c.Access == nil) {
		a.mu.Unlock()
		locked = false
		identity, identityErr = a.accountIdentity(c.Context(), lineToken, adminSurface, c.Coach)
		a.mu.Lock()
		locked = true
		if identityErr != nil {
			fail(502, "Вход временно недоступен")
		}
		if identity == nil || truth(obj(a.db["deletedAccounts"])[str(identity["id"])]) {
			delete(a.sessions, c.Token)
			c.Access = nil
		} else if c.Access == nil || str(c.Access["lineId"]) != str(identity["id"]) {
			c.Access = accessIdentity(identity)
			c.Access["userId"] = a.profileFor(str(identity["id"]), c.role())["id"]
			a.signIn(c, c.Access)
		}
	}
	if identity != nil && truth(obj(a.db["deletedAccounts"])[str(identity["id"])]) {
		fail(403, "Этот аккаунт удалён")
	}

	c.User = a.userByID(str(c.Access["userId"]))
	if c.User != nil && str(c.User["role"]) != c.role() {
		c.User = nil
	}
	origin := adminOrigin()
	if origin == "" && (strings.HasPrefix(c.Origin, "https://") || os.Getenv("NODE_ENV") == "production") {
		origin = defaultAdminOrigin
	}
	c.Admin = (origin == "" || c.Origin == origin) &&
		(!adminSurface || num(c.Access["adminEmailUntil"]) > float64(nowMS())) &&
		(a.admins[str(c.Access["lineId"])] || a.admins[str(c.User["id"])])

	if a.accountBanned(str(c.Access["lineId"])) {
		fail(403, "Этот аккаунт заблокирован")
	}
	if c.Method == http.MethodGet && c.Path == "/api/moderation" && c.URL.Query().Get("view") == "accounts" {
		if !c.Admin {
			fail(403, "Раздел доступен администраторам")
		}
		known := map[string]bool{}
		for _, profile := range rows(a.db["users"]) {
			known[str(profile["lineId"])] = true
		}
		protected := make(map[string]bool, len(a.admins))
		for id, isAdmin := range a.admins {
			protected[id] = isAdmin
		}
		a.mu.Unlock()
		locked = false
		a.adminAccountsWithoutProfiles(c, known, protected)
		return
	}

	if a.privacyRoute(c) {
		return
	}
	if c.Method == http.MethodPost && c.Path == "/api/moderation/registration" {
		if !c.Admin || c.Header.Get("Origin") != c.Origin {
			fail(403, "Раздел доступен администраторам")
		}
		a.mu.Unlock()
		locked = false
		client := &http.Client{Timeout: 30 * time.Second, CheckRedirect: func(*http.Request, []*http.Request) error {
			return http.ErrUseLastResponse
		}}
		result := a.sendAccountModeration(c, M{"action": "registration", "email": c.Input["email"], "profile": c.Input["profile"]}, client)
		c.json(result, 201)
		return
	}

	if c.Path == "/api/chat/events" && c.Method == "GET" {
		a.mu.Unlock()
		locked = false
		a.chatEvents(c)
		return
	}
	if c.Path == "/api/activity/week" && (c.Method == "GET" || c.Method == "POST") {
		a.phoneWeek(c)
		return
	}
	if c.Method == "GET" {
		switch {
		case c.Path == "/api/curling/rank":
			if c.User == nil || str(c.User["role"]) != "athlete" {
				fail(403, "Войдите как спортсмен")
			}
			c.json(a.curlingRank(c.User), 200)
			return
		case c.Path == "/api/athlete/rewards":
			if c.User == nil {
				fail(401, "Сначала войдите в аккаунт")
			}
			if c.User["role"] != "athlete" {
				fail(403, "Рейтинг доступен спортсменам")
			}
			c.json(a.athleteRewards(c.User, time.Now()), 200)
			return
		case c.Path == "/api/state":
			a.state(c)
			return
		case c.Path == "/auth/start":
			a.startLogin(c)
			return
		case c.Path == "/auth/finish":
			a.finishLogin(c, identity, identityErr)
			return
		case c.Path == "/auth/profiles":
			if identityErr != nil {
				fail(502, "Вход временно недоступен")
			}
			if identity == nil {
				fail(401, "Сначала войдите в аккаунт")
			}
			lineID := str(identity["id"])
			var active any
			if a.profileFor(lineID, c.role()) != nil {
				active = c.role()
			}
			c.json(M{"activeRole": active, "roles": rolesOf(a.profiles(lineID)), "appRole": c.role()}, 200)
			return
		case c.Path == "/api/coach-reviews":
			id := c.URL.Query().Get("id")
			if !published(a.userByID(id)) && (c.User == nil || c.User["id"] != id) {
				fail(404, "Тренер не найден")
			}
			c.json(a.reviews(id), 200)
			return
		case strings.HasPrefix(c.Path, "/photo/") || strings.HasPrefix(c.Path, "/certificate/"):
			a.profileImage(c)
			return
		}
		if a.handleChat(c) {
			return
		}
		fail(404, "Страница не найдена")
	}
	if c.Method != "POST" {
		fail(404, "Страница не найдена")
	}
	switch c.Path {
	case "/api/login":
		a.demoLogin(c)
		return
	case "/auth/profiles", "/api/role":
		a.chooseRole(c, identity, identityErr)
		return
	case "/api/profile-view":
		a.profileView(c)
		return
	}
	// Administrators may moderate using the linked identity without a coach or athlete profile.
	if strings.HasPrefix(c.Path, "/api/moderation/") {
		if a.handleChat(c) {
			return
		}
	}
	if c.User == nil {
		fail(401, "Сначала войдите в аккаунт")
	}
	if a.handleChat(c) || a.handleBookings(c) {
		return
	}
	switch {
	case c.Method == "POST" && c.Path == "/api/athlete/rewards/claim":
		c.json(a.claimReward(c.User, c.Input, time.Now()), 200)
	case c.Path == "/api/curling/start" || c.Path == "/api/curling/throw":
		a.curlingAction(c)
	case c.Path == "/api/athlete/photo" && c.role() == "athlete" && truth(c.User["lineId"]):
		updated := copyMap(c.User)
		updated["photo"] = validImage(c.Input["photo"], "Некорректное фото профиля")
		delete(updated, "needsAthletePhoto")
		a.replaceUser(updated)
		c.json(M{"hasAthletePhoto": true}, 200)
	case c.Path == "/api/athlete" && c.role() == "athlete" && truth(c.User["lineId"]):
		a.updateAthlete(c)
	case c.Path == "/api/coach-certificate/check" && c.role() == "coach" && truth(c.User["lineId"]):
		checkCertificatePhoto(c.Input["photo"])
		c.json(M{}, 200)
	case c.Path == "/api/coach-draft" && c.role() == "coach" && truth(c.User["lineId"]):
		drafts := copyMap(obj(a.db["coachDrafts"]))
		id := str(c.User["id"])
		if truth(c.Input["clear"]) {
			delete(drafts, id)
		} else {
			draft := copyMap(c.Input)
			if truth(draft["photo"]) {
				draft["photo"] = validImage(draft["photo"], "Некорректное фото профиля")
			}
			if raw, supplied := draft["certificatePhotos"]; supplied {
				photos, ok := raw.([]any)
				if !ok || len(photos) > maxCoachCertificatePhotos {
					fail(400, "Можно загрузить до 20 документов")
				}
				draft["certificatePhotos"] = checkCertificatePhotos(photos, vals(obj(drafts[id])["certificatePhotos"]))
			}
			drafts[id] = draft
		}
		next := copyMap(a.db)
		next["coachDrafts"] = drafts
		a.save(next)
		c.json(M{}, 200)
	case c.Path == "/api/coach" && c.role() == "coach" && truth(c.User["lineId"]):
		a.updateCoach(c)
	default:
		fail(404, "Действие не найдено")
	}
}
func (a *App) state(c *Request) {
	if !c.Coach {
		c.visitor()
	}
	var account, ownCoach, review, stats, pushKey any
	var bookings = []M{}
	if truth(c.Access["lineId"]) {
		account = M{"id": c.Access["lineId"], "name": c.Access["name"], "roles": rolesOf(a.profiles(str(c.Access["lineId"])))}
		account.(M)["ownCoachId"] = a.profileFor(str(c.Access["lineId"]), "coach")["id"]
	}
	if user := c.User; user != nil {
		a.touchPresence(user)
		bookings = a.listBookings(user)
		for index, booking := range bookings {
			coach := obj(a.userByID(str(booking["coachId"]))["coach"])
			if coach != nil {
				item := copyMap(booking)
				item["coach"] = M{"name": coach["name"], "sport": coach["sport"], "place": coach["place"]}
				bookings[index] = item
			}
		}
		if truth(user["coach"]) {
			card := coachCard(user)
			card["birthYear"] = user["birthYear"]
			ownCoach = card
		}
		if c.Coach {
			review = reviewOf(user)
			stats = a.coachStats(user)
		}
		if truth(user["lineId"]) {
			pushKey = a.pushPublicKey()
		}
	}
	mapsKey := ""
	if !c.Coach {
		mapsKey = os.Getenv("YANDEX_MAPS_API_KEY")
	}
	allowedUser := c.User
	if incompleteCoach(allowedUser) {
		allowedUser = nil
	}
	apk, apkErr := os.Stat(filepath.Join(a.siteDir, "download", "app.apk"))
	var coachDraft any
	if c.role() == "coach" && truth(c.User["lineId"]) {
		coachDraft = privateCoachDraft(obj(obj(a.db["coachDrafts"])[str(c.User["id"])]))
	}
	c.json(M{"hourlyBookingSupported": true, "coachBirthYearSupported": true, "basicProfileSupported": true, "athleteBirthDateSupported": true, "androidAvailable": apkErr == nil && apk.Mode().IsRegular(), "user": a.publicUser(c.User), "isAdmin": c.Admin, "ownCoach": ownCoach, "coachDraft": coachDraft, "review": review, "coachStats": stats,
		"pushKey": pushKey, "account": account, "yandexMapsKey": mapsKey, "googleMapsEmbedKey": os.Getenv("GOOGLE_MAPS_EMBED_KEY"), "coaches": a.catalog(), "landingStats": a.landingStats(), "sportTypes": a.sportTypes(), "bookings": bookings, "trainingRequests": a.visibleRequests(allowedUser)}, 200)
}
func (a *App) profileImage(c *Request) {
	parts := strings.Split(c.Path, "/")
	if len(parts) != 3 && !(len(parts) == 4 && parts[1] == "certificate") {
		fail(404, "Изображение не найдено")
	}
	trainer := a.userByID(parts[2])
	if trainer == nil || (parts[1] == "certificate" && !truth(trainer["coach"])) ||
		(!c.Admin && (!truth(trainer["coach"]) || (!published(trainer) && str(c.Access["userId"]) != parts[2]))) {
		fail(404, "Изображение не найдено")
	}
	encoded := str(trainer["photo"])
	if parts[1] == "certificate" {
		index := 0
		if len(parts) == 4 {
			var err error
			index, err = strconv.Atoi(parts[3])
			if err != nil {
				fail(404, "Изображение не найдено")
			}
		}
		photos := coachCertificatePhotos(trainer)
		if index < 0 || index >= len(photos) {
			fail(404, "Изображение не найдено")
		}
		encoded = str(photos[index])
	}
	a.writePrivatePhoto(c, encoded)
}
func (a *App) startLogin(c *Request) {
	now := float64(nowMS())
	for key, flow := range a.authFlows {
		if num(flow["expires"]) <= now {
			delete(a.authFlows, key)
		}
	}
	if len(a.authFlows) >= 1000 {
		fail(429, "Попробуйте немного позже")
	}
	query := c.URL.Query()
	key, coachID := id(), ""
	for _, coach := range a.catalog() {
		if str(coach["id"]) == query.Get("coach") {
			coachID = str(coach["id"])
			break
		}
	}
	a.authFlows[key] = M{"coachId": coachID, "chat": !c.Coach && query.Get("chat") == "1", "expires": time.Now().Add(30 * time.Minute).UnixMilli()}
	c.setCookie(c.flowName(), key, "/auth", 1800, false)
	section := "login"
	if query.Get("mode") == "register" {
		section = "registration"
	}
	c.redirect("/account?aspart=" + key + "#" + section)
}
func (a *App) finishLogin(c *Request, identity M, identityErr error) {
	key := c.URL.Query().Get("state")
	flow := a.authFlows[key]
	if flow == nil || key != c.cookie(c.flowName()) || num(flow["expires"]) <= float64(nowMS()) {
		c.redirect("/?auth=expired")
		return
	}
	delete(a.authFlows, key)
	c.setCookie(c.flowName(), "", "/auth", -1, false)
	if identityErr != nil {
		c.redirect("/?auth=unavailable")
		return
	}
	if identity == nil {
		c.redirect("/?auth=missing")
		return
	}
	access := accessIdentity(identity)
	profile := a.profileFor(str(identity["id"]), c.role())
	access["userId"] = profile["id"]
	a.signIn(c, access)
	if coachID := str(flow["coachId"]); coachID != "" {
		destination := "/#choose-role/"
		if profile != nil && c.Coach {
			destination = "/#trainer/"
		}
		if profile != nil && !c.Coach {
			destination = "/#book/"
			if truth(flow["chat"]) {
				destination = workspace(false) + "#chat/"
			}
		}
		suffix := ""
		if profile == nil && truth(flow["chat"]) {
			suffix = "/chat"
		}
		c.redirect(destination + url.PathEscape(coachID) + suffix)
		return
	}
	if profile == nil {
		c.redirect("/#choose-role")
	} else {
		c.redirect(workspace(c.Coach) + "#home")
	}
}
func (a *App) chooseRole(c *Request, identity M, identityErr error) {
	access := c.Access
	fromAccount := c.Path == "/auth/profiles"
	if fromAccount {
		if c.Header.Get("Origin") != c.Origin {
			fail(403, "Запрос с другого сайта")
		}
		if identityErr != nil {
			fail(502, "Вход временно недоступен")
		}
		if identity == nil {
			fail(401, "Сначала войдите в аккаунт")
		}
		access = accessIdentity(identity)
	}
	if !truth(access["lineId"]) {
		fail(401, "Сначала войдите в аккаунт")
	}
	role, lineID := c.role(), str(access["lineId"])
	if a.accountBanned(lineID) {
		fail(403, "Этот аккаунт заблокирован")
	}
	if str(c.Input["role"]) != role {
		fail(400, "Откройте приложение для нужной роли")
	}
	profile := a.profileFor(lineID, role)
	next := copyMap(a.db)
	if profile == nil {
		sibling := a.siblingProfile(M{"lineId": lineID, "role": role})
		names := nameFields(sibling)
		profile = M{"id": id(), "lineId": lineID, "role": role, "createdAt": access["createdAt"], "firstName": first(names["firstName"], access["firstName"]),
			"lastName": first(names["lastName"], access["lastName"]), "patronymic": names["patronymic"], "name": first(sibling["name"], access["name"])}
		if !c.Coach {
			profile["needsAthleteProfile"] = true
		}
		next["users"] = append(append([]M{}, rows(a.db["users"])...), profile)
	}
	active := copyMap(obj(a.db["activeProfiles"]))
	active[lineID] = profile["id"]
	next["activeProfiles"] = active
	a.save(next)
	newAccess := copyMap(access)
	newAccess["userId"] = profile["id"]
	a.signIn(c, newAccess)
	if !fromAccount {
		c.json(a.publicUser(profile), 200)
		return
	}
	state := str(c.Input["state"])
	flow := a.authFlows[state]
	if state != c.cookie(c.flowName()) || num(flow["expires"]) <= float64(nowMS()) {
		flow = nil
	}
	coachID := str(flow["coachId"])
	if flow != nil && (!c.Coach || coachID == "") {
		delete(a.authFlows, state)
		c.setCookie(c.flowName(), "", "/auth", -1, false)
	}
	destination := workspace(c.Coach) + "#home"
	if !c.Coach && coachID != "" {
		destination = "/#book/" + url.PathEscape(coachID)
		if truth(flow["chat"]) {
			destination = workspace(false) + "#chat/" + url.PathEscape(coachID)
		}
	}
	c.json(M{"next": destination}, 200)
}

var demoLoginPattern = regexp.MustCompile(`^[a-z0-9_-]{3,30}$`)

func (a *App) demoLogin(c *Request) {
	if strings.HasPrefix(c.Origin, "https://") || os.Getenv("NODE_ENV") == "production" {
		fail(404, "Страница не найдена")
	}
	key, password := strings.ToLower(trim(c.Input["id"])), str(c.Input["password"])
	if !demoLoginPattern.MatchString(key) || len(password) < 8 || len(password) > 128 {
		fail(400, "Проверьте логин и пароль. Пароль от 8 символов.")
	}
	account := a.userByID(key)
	if str(account["role"]) != c.role() || !passwordMatches(password, account["password"]) {
		fail(401, "Неверный логин или пароль")
	}
	a.signIn(c, M{"userId": account["id"]})
	c.json(a.publicUser(account), 200)
}
func (a *App) logout(c *Request, lineToken string) {
	func() {
		a.mu.Lock()
		defer a.mu.Unlock()
		if access := a.getSession(c); access != nil {
			a.removeAndroidPush(str(access["userId"]), str(c.Input["androidPushToken"]))
			a.removePushSubscription(str(access["userId"]), str(c.Input["pushEndpoint"]))
			delete(a.sessions, c.Token)
		}
	}()
	factorToken := c.cookie("line_factor")
	if lineSessionPattern.MatchString(lineToken) || lineSessionPattern.MatchString(factorToken) {
		endpoint := a.upstream.ResolveReference(&url.URL{Path: "/api/auth/logout"})
		request, err := http.NewRequestWithContext(c.Context(), "POST", endpoint.String(), nil)
		if err == nil {
			if lineSessionPattern.MatchString(lineToken) {
				request.AddCookie(&http.Cookie{Name: "line_session", Value: lineToken})
			}
			if lineSessionPattern.MatchString(factorToken) {
				request.AddCookie(&http.Cookie{Name: "line_factor", Value: factorToken})
			}
			if response, err := a.httpClient.Do(request); err == nil {
				response.Body.Close()
			}
		}
	}
	c.setCookie(c.sessionName(), "", "/", -1, true)
	c.setCookie("line_session", "", "/", -1, false)
	c.setCookie("line_factor", "", "/", -1, false)
	c.json(M{}, 200)
}
