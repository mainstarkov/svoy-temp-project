package main

import (
	"bytes"
	"context"
	"crypto/hmac"
	"crypto/rand"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"log"
	"math"
	"net/http"
	"net/http/httputil"
	"net/url"
	"os"
	"os/signal"
	"path/filepath"
	"regexp"
	"strings"
	"sync"
	"syscall"
	"time"
)

type M = map[string]any

type App struct {
	chatFilesDir          string
	chatFilesNeedSync     bool
	mu                    sync.Mutex
	db                    M
	stateFile             string
	siteDir               string
	metros                map[string]bool
	metroData             [][]any
	locations             map[string][]float64
	store                 *profileStore
	sessions              map[string]M
	requireAccountBinding bool
	authFlows             map[string]M
	admins                map[string]bool
	upstream              *url.URL
	httpClient            *http.Client
	chat                  ChatState
	viewBudget            viewBudget
	documents             viewBudget
}

type Request struct {
	*http.Request
	document            *chatDocument
	attachment          *os.File
	W                   http.ResponseWriter
	Path, Origin, Token string
	User, Access, Input M
	Coach, Admin        bool
}

type apiError struct {
	status int
	text   string
}

func fail(status int, text string) { panic(apiError{status, text}) }
func (c *Request) json(value any, status int) {
	data, err := json.Marshal(value)
	if err != nil {
		panic(err)
	}
	c.W.Header().Set("Content-Type", "application/json; charset=utf-8")
	c.W.Header().Set("Cache-Control", "no-store")
	c.W.WriteHeader(status)
	_, _ = c.W.Write(data)
}
func (c *Request) redirect(target string) {
	c.W.Header().Set("Location", target)
	c.W.Header().Set("Cache-Control", "no-store")
	c.W.Header().Set("Referrer-Policy", "no-referrer")
	c.W.WriteHeader(http.StatusSeeOther)
}
func (c *Request) cookie(name string) string {
	value, _ := c.Cookie(name)
	if value == nil {
		return ""
	}
	return value.Value
}
func (c *Request) setCookie(name, value, path string, age int, strict bool) {
	sameSite := http.SameSiteLaxMode
	if strict {
		sameSite = http.SameSiteStrictMode
	}
	http.SetCookie(c.W, &http.Cookie{Name: name, Value: value, Path: path, MaxAge: age, HttpOnly: true, Secure: strings.HasPrefix(c.Origin, "https://"), SameSite: sameSite})
}
func obj(value any) M      { result, _ := value.(M); return result }
func str(value any) string { result, _ := value.(string); return result }
func num(value any) float64 {
	switch n := value.(type) {
	case float64:
		return n
	case int:
		return float64(n)
	case int64:
		return float64(n)
	case json.Number:
		x, _ := n.Float64()
		return x
	}
	return 0
}
func truth(value any) bool {
	switch result := value.(type) {
	case nil:
		return false
	case bool:
		return result
	case string:
		return result != ""
	case float64:
		return result != 0 && !math.IsNaN(result)
	case int:
		return result != 0
	case int64:
		return result != 0
	}
	return true
}
func integer(value any) bool {
	switch value.(type) {
	case float64, int, int64, json.Number:
		n := num(value)
		return !math.IsInf(n, 0) && math.Trunc(n) == n
	}
	return false
}
func rows(value any) []M {
	if ready, ok := value.([]M); ok {
		return ready
	}
	items, _ := value.([]any)
	out := make([]M, 0, len(items))
	for _, item := range items {
		if entry := obj(item); entry != nil {
			out = append(out, entry)
		}
	}
	return out
}
func vals(value any) []any {
	switch ready := value.(type) {
	case []any:
		return ready
	case []string:
		out := make([]any, len(ready))
		for i, item := range ready {
			out[i] = item
		}
		return out
	case []M:
		out := make([]any, len(ready))
		for i, item := range ready {
			out[i] = item
		}
		return out
	}
	return nil
}
func copyMap(original M) M {
	copy := make(M, len(original))
	for key, value := range original {
		copy[key] = value
	}
	return copy
}
func nowMS() int64 { return time.Now().UnixMilli() }
func id() string {
	b := make([]byte, 16)
	if _, err := rand.Read(b); err != nil {
		panic(err)
	}
	b[6] = (b[6] & 0x0f) | 0x40
	b[8] = (b[8] & 0x3f) | 0x80
	x := hex.EncodeToString(b)
	return x[:8] + "-" + x[8:12] + "-" + x[12:16] + "-" + x[16:20] + "-" + x[20:]
}
func env(name, fallback string) string {
	if value := os.Getenv(name); value != "" {
		return value
	}
	return fallback
}
func workspace(_ bool) string {
	return "/account"
}
func (a *App) userByID(userID string) M {
	if userID != "" {
		for _, user := range rows(a.db["users"]) {
			if str(user["id"]) == userID {
				return user
			}
		}
	}
	return nil
}
func (a *App) metro(name string) bool { return a.metros[name] }
func (a *App) sessionActive(token string) bool {
	a.mu.Lock()
	defer a.mu.Unlock()
	session := a.sessions[token]
	return session != nil && num(session["expires"]) > float64(nowMS())
}
func (a *App) save(next M) {
	purgePrivateHistory(next)
	previous := a.db
	defer func() {
		a.purgeRemovedPhotos(previous)
		if err := a.syncSavedChats(previous); err != nil {
			log.Printf("chat files need reconciliation: %v", err)
		}
	}()

	if a.store != nil {
		if err := a.store.save(next); err != nil {
			panic(err)
		}
		a.db = next
		return
	}
	data, err := json.Marshal(next)
	if err != nil {
		panic(err)
	}
	file, err := os.CreateTemp(filepath.Dir(a.stateFile), ".svoy-db-*")
	if err != nil {
		panic(err)
	}
	defer os.Remove(file.Name())
	if _, err = file.Write(data); err == nil {
		err = file.Sync()
	}
	if closeErr := file.Close(); err == nil {
		err = closeErr
	}
	if err == nil {
		err = os.Rename(file.Name(), a.stateFile)
	}
	if err != nil {
		panic(err)
	}
	a.db = next
}
func loadApp(siteDir, stateFile string) (*App, error) {
	upstream, err := url.Parse(env("LINE_ORIGIN", "http://127.0.0.1:4173"))
	if err != nil || upstream.Host == "" || (upstream.Scheme != "http" && upstream.Scheme != "https") {
		return nil, errors.New("invalid LINE_ORIGIN")
	}
	a := &App{db: M{}, siteDir: siteDir, stateFile: stateFile, metros: map[string]bool{}, locations: map[string][]float64{}, sessions: map[string]M{}, requireAccountBinding: true, authFlows: map[string]M{}, admins: map[string]bool{}, upstream: upstream, httpClient: &http.Client{Timeout: 3 * time.Second}}
	for _, item := range strings.Split(os.Getenv("SVOY_ADMIN_ACCOUNT_IDS"), ",") {
		if v := strings.TrimSpace(item); v != "" {
			a.admins[v] = true
		}
	}
	a.chatFilesDir = os.Getenv("SVOY_CHAT_FILES_DIR")
	if strings.EqualFold(filepath.Ext(stateFile), ".db") {
		a.store, err = openProfileStore(stateFile)
		if err != nil {
			return nil, err
		}
		legacyPath := os.Getenv("ASPART_IMPORT_JSON")
		if legacyPath == "" {
			legacyPath = filepath.Join(filepath.Dir(stateFile), "app.json")
		}
		a.db, err = a.store.load(legacyPath)
		if err != nil {
			a.store.close()
			return nil, err
		}
		seed := env("SVOY_DEMO_SEED", filepath.Join(siteDir, "migrations", "demo_profiles.json"))
		if err = a.store.seedStations(siteDir); err == nil && seed != "off" {
			err = a.store.seedDemos(seed, os.Getenv("SVOY_DEMO_SEED") == "")
		}
		if err == nil {
			err = a.store.seedSports(filepath.Join(siteDir, "migrations", "sport_types.json"))
		}
		if err == nil {
			err = a.store.seedLegacySports(rows(a.db["users"]))
		}
		if err != nil {
			a.store.close()
			return nil, err
		}
		a.db["users"], err = a.store.profiles()
		if err != nil {
			a.store.close()
			return nil, err
		}
		a.locations, a.metroData, err = a.store.locations()
		if err != nil {
			a.store.close()
			return nil, err
		}
		for _, station := range a.metroData {
			if len(station) > 3 && str(station[3]) != "" {
				a.metros[str(station[0])] = true
			}
		}
		return a, nil
	}
	raw, err := os.ReadFile(filepath.Join(siteDir, "metro.json"))
	if err != nil {
		return nil, err
	}
	if err = json.Unmarshal(raw, &a.metroData); err != nil {
		return nil, err
	}
	for _, s := range a.metroData {
		if len(s) > 0 {
			a.metros[str(s[0])] = true
		}
		if len(s) > 2 {
			a.locations[str(s[0])] = []float64{num(s[1]), num(s[2])}
		}
	}
	raw, err = os.ReadFile(stateFile)
	if err == nil {
		if err = json.Unmarshal(raw, &a.db); err != nil {
			return nil, err
		}
		if a.db == nil {
			return nil, errors.New("empty data file")
		}
	}
	if err != nil && !errors.Is(err, os.ErrNotExist) {
		return nil, err
	}
	if errors.Is(err, os.ErrNotExist) {
		a.db = M{"users": []M{}, "bookings": []M{}}
	}
	return a, nil
}
func (a *App) configuredOrigin(r *http.Request, coach bool) string {
	switch host := strings.ToLower(r.Host); host {
	case "svtp.duckdns.org", "coach.svtp.duckdns.org", "trener.svtp.duckdns.org",
		"athlete.svtp.duckdns.org", "admin.svtp.duckdns.org":
		return "https://" + host
	}
	if admin, err := url.Parse(adminOrigin()); err == nil && admin.Scheme == "https" && strings.EqualFold(admin.Host, r.Host) {
		return admin.Scheme + "://" + admin.Host
	}
	name := "ATHLETE_APP_URL"
	if coach {
		name = "COACH_APP_URL"
	}
	if value := os.Getenv(name); value != "" {
		if parsed, err := url.Parse(value); err == nil && parsed.Host != "" {
			return parsed.Scheme + "://" + parsed.Host
		}
	}
	return "http://" + r.Host
}

var lineSessionPattern = regexp.MustCompile(`^[a-zA-Z0-9_-]+$`)

func (a *App) accountIdentity(ctx context.Context, token string, admin, coach bool) (M, error) {
	if !lineSessionPattern.MatchString(token) {
		return nil, nil
	}
	target := a.upstream.ResolveReference(&url.URL{Path: "/api/auth/session"})
	request, err := http.NewRequestWithContext(ctx, "GET", target.String(), nil)
	if err != nil {
		return nil, err
	}
	request.Header.Set("Cookie", "line_session="+token)
	request.Header.Set("X-Aspart-House", "1")
	if coach {
		request.Header.Set("X-Aspart-House", "coach")
	}
	if admin {
		request.Header.Set("X-Svoy-Admin-Surface", "1")
	}
	response, err := a.httpClient.Do(request)
	if err != nil {
		return nil, err
	}
	defer response.Body.Close()
	if response.StatusCode != 200 {
		return nil, fmt.Errorf("upstream status %d", response.StatusCode)
	}
	var result struct {
		Account         M
		AdminEmailUntil int64
	}
	err = json.NewDecoder(io.LimitReader(response.Body, 65537)).Decode(&result)
	if str(result.Account["id"]) == "" {
		return nil, err
	}
	if admin {
		result.Account["adminEmailUntil"] = float64(result.AdminEmailUntil)
	}
	return result.Account, err
}

var authProxyTransport = func() *http.Transport {
	transport := http.DefaultTransport.(*http.Transport).Clone()
	transport.ResponseHeaderTimeout = 30 * time.Second
	transport.MaxConnsPerHost = 64
	return transport
}()

// The auth service accepts phone requests only for the signed-in profile on its own Android surface.
func (a *App) approvedPhoneIdentity(c *Request) string {
	if c.Path != "/api/account/phone" && !strings.HasPrefix(c.Path, "/api/account/phone/") {
		return ""
	}
	c.Token = c.cookie(c.sessionName())
	validSession := func() (string, string) {
		a.mu.Lock()
		defer a.mu.Unlock()
		session := a.getSession(c)
		profile := a.userByID(str(session["userId"]))
		identity := str(session["lineId"])
		if identity == "" || str(profile["lineId"]) != identity || str(profile["role"]) != c.role() ||
			(c.Coach && str(reviewOf(profile)["status"]) == "archived") || truth(profile["banned"]) || a.accountBanned(identity) {
			return "", ""
		}
		return identity, str(session["accountSessionBinding"])
	}
	identity, binding := validSession()
	if identity == "" {
		return ""
	}
	if binding != "" {
		// The phone proxy can otherwise generate a trusted proof even after
		// the upstream account session was revoked. Never issue that proof
		// without checking the same bound account session as normal routes.
		token := c.cookie("line_session")
		if !lineSessionPattern.MatchString(token) || !hmac.Equal([]byte(binding), []byte(accountSessionBinding(token))) {
			return ""
		}
		account, err := a.accountIdentity(c.Context(), token, c.adminSurface(), c.Coach)
		if err != nil || str(account["id"]) != identity {
			return ""
		}
		currentID, currentBinding := validSession()
		if currentID != identity || currentBinding != binding {
			return ""
		}
	}
	return identity
}

func (a *App) proxyAccount(c *Request) {
	if c.Path == "/api/account/phone" || strings.HasPrefix(c.Path, "/api/account/phone/") {
		if c.Header.Get("X-Svoy-Android-Client") != c.role() || c.Header.Get("Sec-Fetch-Site") != "" {
			c.json(M{"error": "Откройте профиль в приложении для Android."}, 403)
			return
		}
	}

	approvedPhoneID := a.approvedPhoneIdentity(c)
	page := c.Path == "/account"
	proxy := &httputil.ReverseProxy{Transport: authProxyTransport, Rewrite: func(req *httputil.ProxyRequest) {
		req.SetURL(a.upstream)
		if page {
			req.Out.URL.Path = "/"
		}
		req.Out.Header.Set("X-Svoy-Client-IP", clientIP(req.In))
		req.Out.Header.Del("X-Svoy-Approved-Phone-Account")
		req.Out.Header.Del("X-Svoy-Phone-Proof")
		req.Out.Header.Del("X-Svoy-Phone-Time")
		if approvedPhoneID != "" {
			req.Out.Header.Set("X-Svoy-Approved-Phone-Account", approvedPhoneID)
			if secret := os.Getenv("SVOY_MODERATION_SECRET"); len(secret) >= 32 {
				stamp := fmt.Sprint(time.Now().Unix())
				mac := hmac.New(sha256.New, []byte(secret))
				mac.Write([]byte(approvedPhoneID + "\n" + stamp + "\n" + req.Out.Method + "\n" + req.Out.URL.Path))
				req.Out.Header.Set("X-Svoy-Phone-Time", stamp)
				req.Out.Header.Set("X-Svoy-Phone-Proof", hex.EncodeToString(mac.Sum(nil)))
			}
		}
		req.Out.Header.Del("Cookie")
		for _, cookie := range c.Cookies() {
			if strings.HasPrefix(cookie.Name, "line_") {
				req.Out.AddCookie(cookie)
			}
		}
		req.Out.Header.Set("X-Aspart-House", "1")
		req.Out.Header.Del("X-Svoy-Admin-IDs")
		if c.adminSurface() {
			req.Out.Header.Set("X-Svoy-Admin-Surface", "1")
			req.Out.Header.Set("X-Svoy-Admin-IDs", os.Getenv("SVOY_ADMIN_ACCOUNT_IDS"))
		} else {
			req.Out.Header.Del("X-Svoy-Admin-Surface")
		}
		if c.Coach {
			req.Out.Header.Set("X-Aspart-House", "coach")
		}
		switch c.Origin {
		case "https://trener.svtp.duckdns.org":
			req.Out.Header.Set("X-Aspart-House", "coach-new")
		case "https://athlete.svtp.duckdns.org":
			req.Out.Header.Set("X-Aspart-House", "athlete-new")
		}
	}, ErrorHandler: func(_ http.ResponseWriter, _ *http.Request, _ error) {
		c.json(M{"error": "Вход временно недоступен. Попробуйте ещё раз."}, 502)
	}}
	if page {
		proxy.ModifyResponse = func(response *http.Response) error {
			defer response.Body.Close()
			content, err := io.ReadAll(io.LimitReader(response.Body, 2<<20))
			if err != nil {
				return err
			}
			title := "Свой темп"
			if c.Coach {
				title += " · Тренерам"
			}
			html := strings.ReplaceAll(string(content), "Линия — вход по почте", title)
			html = strings.ReplaceAll(html, "Вход в Линию по одноразовому коду из письма.", "Вход в «Свой темп» по одноразовому коду из письма.")
			if c.Coach {
				html = strings.Replace(html, "</head>", `<link rel="stylesheet" href="/coach-auth.css?v=gobi1532"></head>`, 1)
				html = strings.Replace(html, "<body ", "<body data-app=\"coach\" ", 1)
			}
			response.Body = io.NopCloser(strings.NewReader(html))
			response.ContentLength = int64(len(html))
			response.Header.Del("Content-Length")
			response.Header.Set("Cache-Control", "no-store")
			response.Header.Set("Referrer-Policy", "no-referrer")
			return nil
		}
	}
	proxy.ServeHTTP(c.W, c.Request)
}

var assetTypes = map[string]string{
	"metro-map.html": "text/html; charset=utf-8", "metro-points.json": "application/json", "metro-scheme.webp": "image/webp",
	"coach-auth.css":      "text/css",
	"arcade.html":         "text/html",
	"arcade.js":           "text/javascript",
	"arcade-sprites.png":  "image/png",
	"tower.png":           "image/png",
	"race-sounds.js":      "text/javascript",
	"curling.js":          "text/javascript",
	"curling.css":         "text/css",
	"frozen-lake.webp":    "image/webp",
	"race-credits.txt":    "text/plain",
	"chat_aurora.wav":     "audio/wav",
	"chat_two_drops.wav":  "audio/wav",
	"chat_snow.wav":       "audio/wav",
	"chat_wood.wav":       "audio/wav",
	"chat_soft_chime.wav": "audio/wav",
	"chat_dawn.wav":       "audio/wav",

	"admin-login.js":         "text/javascript; charset=utf-8",
	"admin-login.css":        "text/css; charset=utf-8",
	"admin-profile.html":     "text/html; charset=utf-8",
	"registration-help.html": "text/html; charset=utf-8",
	"registration-help.js":   "text/javascript; charset=utf-8",
	"athlete-auth.js":        "text/javascript", "athlete-auth.css": "text/css",
	"download/app.apk":            "application/vnd.android.package-archive",
	"coach-landing-theme.js":      "text/javascript",
	"coach-landing.html":          "text/html; charset=utf-8",
	"coach-landing-strength.webp": "image/webp", "coach-landing-session.webp": "image/webp", "svoy-landing-training.webp": "image/webp",
	"winter-valley.webp": "image/webp", "fox-team.webp": "image/webp",
	"districts.png": "image/png", "mountains.png": "image/png", "companions.png": "image/png",
	"alpine.png": "image/png", "alpine.html": "text/html", "ice.html": "text/html", "rink.svg": "image/svg+xml",
	"fox.svg": "image/svg+xml", "glass.css": "text/css", "winter.css": "text/css", "slope.js": "text/javascript",
	"index.html": "text/html", "app.js": "text/javascript", "style.css": "text/css", "landing.css": "text/css", "metro.json": "application/json",
	"line-hero.jpg": "image/jpeg", "training-hero.jpg": "image/jpeg", "push-worker.js": "text/javascript",
	"manifest.webmanifest": "application/manifest+json", "favicon.ico": "image/x-icon", "chat-notification.mp3": "audio/mpeg",
	"athlete-avatar.webp": "image/webp", "athlete-avatar-still.webp": "image/webp", "support-icon.webp": "image/webp",
	"svoy-landing-training.jpg": "image/jpeg", "svoy-sport-photo-grid.webp": "image/webp",
	"app-icon-192.png": "image/png", "app-icon-512.png": "image/png",
}

func (a *App) serveAsset(c *Request) bool {
	name := strings.TrimPrefix(c.Path, "/")
	if name == "metro.json" && a.store != nil {
		data, err := json.Marshal(a.metroData)
		if err != nil {
			panic(err)
		}
		c.W.Header().Set("Content-Type", "application/json; charset=utf-8")
		c.W.Header().Set("Cache-Control", "public, max-age=300")
		_, _ = c.W.Write(data)
		return true
	}
	if name == "" {
		name = "index.html"
	}
	kind := assetTypes[name]
	if strings.HasPrefix(name, "coach-") && strings.HasSuffix(name, ".jpg") {
		kind = "image/jpeg"
	}
	if kind == "" {
		return false
	}
	file, err := os.Open(filepath.Join(a.siteDir, name))
	if err != nil {
		fail(404, "Страница не найдена")
	}
	defer file.Close()
	info, err := file.Stat()
	if err != nil {
		panic(err)
	}
	c.W.Header().Set("Content-Type", kind)
	if name == "download/app.apk" {
		c.W.Header().Set("Content-Disposition", `attachment; filename="svoy-temp.apk"`)
	}
	c.W.Header().Set("Cache-Control", "no-cache")
	if name == "metro-map.html" || name == "ice.html" || name == "alpine.html" || name == "arcade.html" {
		c.W.Header().Set("X-Frame-Options", "SAMEORIGIN")
		c.W.Header().Set("Content-Security-Policy", "frame-ancestors 'self'; object-src 'none'; base-uri 'self'")
	}
	http.ServeContent(c.W, c.Request, name, info.ModTime(), file)
	return true
}

func (a *App) ServeHTTP(w http.ResponseWriter, r *http.Request) {
	coach := coachRequest(r)
	c := &Request{Request: r, W: w, Path: r.URL.Path, Coach: coach, Origin: a.configuredOrigin(r, coach)}
	defer func() {
		if result := recover(); result != nil {
			if failure, ok := result.(apiError); ok {
				c.json(M{"error": failure.text}, failure.status)
				return
			}
			log.Printf("request failed on %s: %v", c.Path, result)
			c.json(M{"error": "Ошибка сервера"}, 500)
		}
	}()
	securityHeaders(w)
	if strings.HasPrefix(c.Origin, "https://") {
		w.Header().Set("Strict-Transport-Security", "max-age=31536000")
	}
	if c.Path != "/api/chat/events" {
		_ = http.NewResponseController(w).SetWriteDeadline(time.Now().Add(40 * time.Second))
	}
	if file, ok := strings.CutPrefix(c.Path, "/api/name-prefixes/"); r.Method == "GET" && ok {
		serveNamePrefix(w, r, file)
		return
	}
	if r.Method == "GET" && c.Path == "/api/name-directory" {
		w.Header().Set("Content-Type", "application/json; charset=utf-8")
		w.Header().Set("Cache-Control", "public, max-age=3600")
		_, _ = w.Write(nameDirectory)
		return
	}

	if r.Method == "POST" && r.Header.Get("Origin") != c.Origin {
		fail(403, "Запрос с другого сайта")
	}
	if c.Path == "/api/profile-view" && r.Method == "POST" && !a.viewBudget.allow(clientIP(r), time.Now()) {
		w.Header().Set("Retry-After", "60")
		fail(429, "Слишком много запросов. Попробуйте через минуту.")
	}
	if c.adminSurface() && r.Method == http.MethodGet {
		switch c.Path {
		case "/":
			c.redirect("/account#reviews")
			return
		case "/auth/start", "/account":
			if c.Path == "/auth/start" || r.URL.Query().Has("aspart") {
				login, err := os.ReadFile(filepath.Join(a.siteDir, "admin-login.html"))
				if err != nil {
					fail(503, "Вход временно недоступен")
				}
				w.Header().Set("Content-Type", "text/html; charset=utf-8")
				w.Header().Set("Cache-Control", "no-store")
				_, _ = w.Write(login)
				return
			}
		}
	}
	if r.Method == "GET" && c.Path == "/account" && !r.URL.Query().Has("aspart") {
		html, err := os.ReadFile(filepath.Join(a.siteDir, "index.html"))
		if err != nil {
			panic(err)
		}
		tag := `<body data-workspace="account">`
		if coach {
			tag = `<body data-workspace="account" data-app="coach">`
		} else if c.adminSurface() {
			tag = `<body data-workspace="account" data-admin-site>`
		}
		w.Header().Set("Content-Type", "text/html; charset=utf-8")
		w.Header().Set("Cache-Control", "no-store")
		_, _ = w.Write(bytes.Replace(html, []byte("<body>"), []byte(tag), 1))
		return
	}
	if r.Method == "GET" && c.Path == "/account" && !c.adminSurface() && r.URL.Query().Has("aspart") {
		w.Header().Set("Cache-Control", "no-store")
		html, err := os.ReadFile(filepath.Join(a.siteDir, "athlete-auth.html"))
		if err != nil {
			fail(503, "Вход временно недоступен")
		}
		if coach {
			html = bytes.Replace(html, []byte(`<body `), []byte(`<body data-app="coach" `), 1)
		}
		w.Header().Set("Content-Type", "text/html; charset=utf-8")
		_, _ = w.Write(html)
		return
	}
	if c.Path == "/account" || strings.HasPrefix(c.Path, "/assets/") || strings.HasPrefix(c.Path, "/api/auth/") || strings.HasPrefix(c.Path, "/api/account/") {
		if r.Method != "GET" && r.Method != "POST" {
			fail(405, "Действие недоступно")
		}
		if r.Header.Get("X-Svoy-Device") != "" {
			func() { a.mu.Lock(); defer a.mu.Unlock(); a.checkDevice(c) }()
			r.Header.Del("X-Svoy-Device")
		}
		a.proxyAccount(c)
		return
	}
	if (r.Method == "GET" || r.Method == "HEAD") && a.serveAsset(c) {
		return
	}
	if r.Method == "POST" {
		limit := int64(8192)
		if c.Path == "/api/chat/send" || c.Path == "/api/support" || c.Path == "/api/moderation/chat/send" {
			limit = 1 << 20
		}
		if c.Path == "/api/athlete" || c.Path == "/api/training-requests" {
			limit = 65536
		}
		if c.Path == "/api/coach" || c.Path == "/api/coach-draft" {
			limit = 8 * 1024 * 1024
		} else if c.Path == "/api/moderation/profile-media" {
			limit = 512 * 1024
		} else if c.Path == "/api/coach-certificate/check" {
			limit = 400 * 1024
		} else if c.Path == "/api/athlete/photo" {
			limit = 192 * 1024
		}
		document := (c.Path == "/api/chat/send" || c.Path == "/api/support") && r.Header.Get("X-Svoy-Document") == "1"
		if document {
			a.beginDocument(c)
			select {
			case documentSlots <- struct{}{}:
				defer func() { <-documentSlots }()
			default:
				fail(429, "Обрабатываем другие файлы. Попробуйте чуть позже.")
			}
			limit = 7 << 20
		}
		var err error
		content, err := io.ReadAll(http.MaxBytesReader(w, r.Body, limit))
		if err != nil {
			var over *http.MaxBytesError
			if errors.As(err, &over) {
				fail(413, "Слишком большой запрос")
			}
			fail(400, "Не удалось прочитать данные")
		}
		if json.Unmarshal(content, &c.Input) != nil || c.Input == nil {
			fail(400, "Не удалось прочитать данные")
		}
		if document {
			a.prepareDocument(c)
		}
	}
	a.route(c)
	c.streamAttachment()
}

func aLocation() string { return "127.0.0.1:" + env("PORT", "4182") }
func main() {
	syscall.Umask(0077)
	if len(os.Args) == 2 && os.Args[1] == "coach-gateway" {
		if err := coachGateway(); err != nil {
			log.Fatal(err)
		}
		return
	}
	siteDir := env("SVOY_SITE_DIR", ".")
	a, err := loadApp(siteDir, env("ASPART_DB", filepath.Join(siteDir, "../../work/aspart-house-data.json")))
	if err != nil {
		log.Fatal(err)
	}
	if err := a.syncSavedChats(nil); err != nil {
		log.Fatal(err)
	}
	if os.Getenv("SVOY_MIGRATE_ONLY") == "1" {
		if a.store == nil {
			log.Fatal("SQLite database required")
		}
		a.store.close()
		return
	}
	go watchAndroidReleases(a.stateFile)
	server := &http.Server{Addr: aLocation(), Handler: a, ReadHeaderTimeout: 5 * time.Second, ReadTimeout: 20 * time.Second, IdleTimeout: 60 * time.Second, MaxHeaderBytes: 32768}
	if err := serve(server); err != nil {
		log.Fatal(err)
	}
}
func serve(server *http.Server) error {
	ctx, cancel := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
	defer cancel()
	done := make(chan error, 1)
	go func() { done <- server.ListenAndServe() }()
	fmt.Println("http://" + server.Addr)
	select {
	case err := <-done:
		if !errors.Is(err, http.ErrServerClosed) {
			return err
		}
	case <-ctx.Done():
		shutdown, finish := context.WithTimeout(context.Background(), 4*time.Second)
		defer finish()
		if server.Shutdown(shutdown) != nil {
			_ = server.Close()
		}
	}
	return nil
}
