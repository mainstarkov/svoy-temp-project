package main

import (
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
	"maps"
	"net"
	"net/http"
	"os"
	"os/signal"
	"path/filepath"
	"regexp"
	"strings"
	"sync"
	"syscall"
	"time"
)

type identity struct {
	Key      string `json:"identityKey"`
	Provider string `json:"provider"`
	Email    string `json:"email"`
	Name     string `json:"name"`
	Username string `json:"username"`
	Verified bool   `json:"emailVerified,omitempty"`
}

type profile struct {
	FirstName string `json:"firstName"`
	LastName  string `json:"lastName"`
	Username  string `json:"username"`
}

type account struct {
	TOTPBox       string `json:"totpBox,omitempty"`
	LastTOTP      int64  `json:"lastTotp,omitempty"`
	VerifiedPhone string `json:"verifiedPhone,omitempty"`
	profile
	ID            string     `json:"id"`
	Email         string     `json:"email"`
	EmailVerified bool       `json:"emailVerified"`
	Emails        []string   `json:"emails"`
	Identities    []identity `json:"identities"`
	CreatedAt     string     `json:"createdAt"`
}

type session struct {
	Factor     string    `json:"factor,omitempty"`
	AccountID  string    `json:"accountId"`
	AdminEmail bool      `json:"adminMfa,omitempty"`
	Expires    time.Time `json:"expires"`
}

type service struct {
	factors         map[string]*factorFlow
	phoneChallenges map[string]*phoneChallenge
	deliverSMS      func(string, string) error
	mu              sync.Mutex
	accounts        []account
	sessions        map[string]session
	captchas        map[string]*verification
	codes           map[string]*verification
	oauthFlows      map[string]oauthFlow
	androidGrants   map[string]androidGrant
	attempts        map[string][]time.Time
	sending         map[string]bool
	store           string
	secret          []byte
	secure          bool
	deliver         func(string, string, string) error
	exchange        func(*http.Request, oauthFlow, string, string, string) (identity, error)
}

func env(key, fallback string) string {
	if value := strings.TrimSpace(os.Getenv(key)); value != "" {
		return value
	}
	return fallback
}

func newService(store string) (*service, error) {
	s := &service{
		factors:         make(map[string]*factorFlow),
		phoneChallenges: make(map[string]*phoneChallenge),
		accounts:        []account{}, sessions: make(map[string]session),
		captchas: make(map[string]*verification), codes: make(map[string]*verification),
		oauthFlows: make(map[string]oauthFlow), attempts: make(map[string][]time.Time),
		sending: make(map[string]bool), store: store, deliver: sendMail, exchange: exchangeOAuth,
		// Production can terminate TLS at the reverse proxy, so APP_URL alone
		// must not decide whether authentication cookies require HTTPS.
		secret: []byte(env("SESSION_SECRET", randomHex(32))), secure: strings.EqualFold(env("NODE_ENV", ""), "production") || strings.HasPrefix(strings.ToLower(env("APP_URL", "")), "https://"),
	}
	file, err := os.Open(store)
	if errors.Is(err, os.ErrNotExist) {
		return s, nil
	}
	if err != nil {
		return nil, err
	}
	defer file.Close()
	if err := file.Chmod(0600); err != nil {
		return nil, err
	}
	data, err := io.ReadAll(file)
	if err != nil {
		return nil, err
	}
	if err = json.Unmarshal(data, &s.accounts); err != nil {
		return nil, fmt.Errorf("read account store: %w", err)
	}
	if err = s.loadSessions(); err != nil {
		return nil, err
	}
	return s, nil
}

func (s *service) loadSessions() error {
	data, err := os.ReadFile(s.store + ".sessions")
	if errors.Is(err, os.ErrNotExist) {
		return nil
	}
	if err != nil {
		return err
	}
	var stored map[string]session
	if err := json.Unmarshal(data, &stored); err != nil {
		return fmt.Errorf("read session store: %w", err)
	}
	now := time.Now()
	for key, item := range stored {
		if sessionTokenPattern.MatchString(key) && now.Before(item.Expires) {
			s.sessions[key] = item
		}
	}
	return nil
}

func (s *service) saveAccount(updated account) error {
	entries := append([]account{}, s.accounts...)
	index := -1
	for i := range entries {
		if entries[i].ID == updated.ID {
			index = i
			break
		}
	}
	if index < 0 {
		entries = append(entries, updated)
	} else {
		entries[index] = updated
	}
	return s.saveAccounts(entries)
}

func (s *service) saveAccounts(entries []account) error {
	if err := writePrivateJSON(s.store, entries); err != nil {
		return err
	}
	s.accounts = entries
	return nil
}

func writePrivateJSON(path string, value any) error {
	data, err := json.Marshal(value)
	if err != nil {
		return err
	}
	dir := filepath.Dir(path)
	if err = os.MkdirAll(dir, 0700); err != nil {
		return err
	}
	file, err := os.CreateTemp(dir, ".auth-store-*")
	if err != nil {
		return err
	}
	defer os.Remove(file.Name())
	if _, err = file.Write(data); err == nil {
		err = file.Sync()
	}
	if closeErr := file.Close(); err == nil {
		err = closeErr
	}
	if err != nil {
		return err
	}
	return os.Rename(file.Name(), path)
}

func (s *service) byEmail(email string) *account {
	for i := range s.accounts {
		a := &s.accounts[i]
		for _, item := range a.Emails {
			if item == email {
				return a
			}
		}
		for _, item := range a.Identities {
			if item.Verified && item.Email == email {
				return a
			}
		}
	}
	return nil
}

func (s *service) byIdentityKey(key string) *account {
	if key == "" {
		return nil
	}
	for i := range s.accounts {
		for _, linked := range s.accounts[i].Identities {
			if linked.Key == key {
				return &s.accounts[i]
			}
		}
	}
	return nil
}

func (s *service) usernameTaken(name string) bool {
	if strings.EqualFold(name, "admin") || strings.EqualFold(name, "support") {
		return true
	}
	for _, a := range s.accounts {
		if strings.EqualFold(a.Username, name) {
			return true
		}
	}
	return false
}

func randomHex(n int) string {
	data := make([]byte, n)
	if _, err := rand.Read(data); err != nil {
		panic("system randomness unavailable")
	}
	return hex.EncodeToString(data)
}

func (s *service) hash(value string) []byte {
	mac := hmac.New(sha256.New, s.secret)
	_, _ = io.WriteString(mac, value)
	return mac.Sum(nil)
}
func (s *service) hashToken(value string) string {
	return hex.EncodeToString(s.hash("session:" + value))
}
func cookie(r *http.Request, name string) string {
	value, err := r.Cookie(name)
	if err != nil {
		return ""
	}
	return value.Value
}
func (s *service) putCookie(w http.ResponseWriter, name, value string, seconds int) {
	http.SetCookie(w, &http.Cookie{Name: name, Value: value, Path: "/", HttpOnly: true, Secure: s.secure, SameSite: http.SameSiteLaxMode, MaxAge: seconds})
}
func (s *service) active(r *http.Request) *account {
	token := cookie(r, "line_session")
	if !sessionTokenPattern.MatchString(token) {
		return nil
	}
	hash := s.hashToken(token)
	item, found := s.sessions[hash]
	if !found || item.AdminEmail != (r.Header.Get(adminSurfaceHeader) == "1") {
		return nil
	}
	if protected(r) && item.Factor != "phone" && (item.Factor != "totp" || strings.HasPrefix(surfaceOf(r), "coach")) {
		return nil
	}
	if !time.Now().Before(item.Expires) {
		delete(s.sessions, hash)
		return nil
	}
	for i := range s.accounts {
		if s.accounts[i].ID == item.AccountID {
			return &s.accounts[i]
		}
	}
	return nil
}

const (
	sessionLifetime      = 30 * 24 * time.Hour
	adminSessionLifetime = 7 * 24 * time.Hour
	adminSurfaceHeader   = "X-Svoy-Admin-Surface"
)

func (s *service) signIn(w http.ResponseWriter, r *http.Request, id string) error {
	return s.createSession(w, r, id, false)
}

func (s *service) createSession(w http.ResponseWriter, r *http.Request, id string, admin bool) error {
	return s.issueSession(w, r, id, admin, "")
}
func (s *service) issueSession(w http.ResponseWriter, r *http.Request, id string, admin bool, method string) error {
	lifetime := sessionLifetime
	if admin {
		lifetime = adminSessionLifetime
	}
	updated := maps.Clone(s.sessions)
	delete(updated, s.hashToken(cookie(r, "line_session")))
	token := randomHex(32)
	updated[s.hashToken(token)] = session{Factor: method, AccountID: id, AdminEmail: admin, Expires: time.Now().Add(lifetime)}
	if err := s.saveSessions(updated); err != nil {
		return err
	}
	s.putCookie(w, "line_session", token, int(lifetime/time.Second))
	return nil
}

func (s *service) saveSessions(updated map[string]session) error {
	now := time.Now()
	for key, item := range updated {
		if !now.Before(item.Expires) {
			delete(updated, key)
		}
	}
	if err := writePrivateJSON(s.store+".sessions", updated); err != nil {
		return err
	}
	s.sessions = updated
	return nil
}

var sessionTokenPattern = regexp.MustCompile("^[a-f0-9]{64}$")

func publicAccount(a *account) any {
	if a == nil {
		return nil
	}
	identities := make([]map[string]string, 0, len(a.Identities))
	for _, item := range a.Identities {
		identities = append(identities, map[string]string{"provider": item.Provider, "email": item.Email, "name": item.Name})
	}
	emails := a.Emails
	if emails == nil {
		emails = []string{}
	}
	return map[string]any{"id": a.ID, "firstName": a.FirstName, "lastName": a.LastName, "username": a.Username,
		"email": a.Email, "emailVerified": a.EmailVerified, "emails": emails, "identities": identities, "createdAt": a.CreatedAt}
}

func respond(w http.ResponseWriter, status int, value any) {
	w.Header().Set("Cache-Control", "no-store")
	w.Header().Set("Content-Type", "application/json; charset=utf-8")
	w.WriteHeader(status)
	_ = json.NewEncoder(w).Encode(value)
}
func reject(w http.ResponseWriter, status int, code, message string) {
	result := map[string]any{"error": message}
	if code != "" {
		result["code"] = code
	}
	respond(w, status, result)
}
func decode(w http.ResponseWriter, r *http.Request, data any) bool {
	decoder := json.NewDecoder(http.MaxBytesReader(w, r.Body, 16384))
	if err := decoder.Decode(data); err != nil {
		var max *http.MaxBytesError
		if errors.As(err, &max) {
			reject(w, http.StatusRequestEntityTooLarge, "", "Запрос слишком большой")
		} else {
			reject(w, 400, "", "Некорректный запрос")
		}
		return false
	}
	if err := decoder.Decode(new(any)); err != io.EOF {
		reject(w, 400, "", "Некорректный запрос")
		return false
	}
	return true
}

func clientKey(r *http.Request) string {
	host, _, err := net.SplitHostPort(r.RemoteAddr)
	if err == nil {
		if proxy := net.ParseIP(host); proxy != nil && proxy.IsLoopback() {
			if client := net.ParseIP(r.Header.Get("X-Svoy-Client-IP")); client != nil {
				return client.String()
			}
		}
		return host
	}
	return r.RemoteAddr
}
func (s *service) allow(key string, window, cooldown time.Duration, max int, record bool) bool {
	now := time.Now()
	list := s.attempts[key]
	active := list[:0]
	for _, timestamp := range list {
		if now.Sub(timestamp) < window {
			active = append(active, timestamp)
		}
	}
	s.attempts[key] = active
	if len(active) >= max || (len(active) > 0 && now.Sub(active[len(active)-1]) < cooldown) {
		return false
	}
	if record {
		s.attempts[key] = append(active, now)
	}
	return true
}

func (s *service) sweep() {
	now := time.Now()
	for k, f := range s.factors {
		if !now.Before(f.until) {
			delete(s.factors, k)
		}
	}
	for id, item := range s.captchas {
		if !now.Before(item.expires) {
			delete(s.captchas, id)
		}
	}
	for id, item := range s.codes {
		if !now.Before(item.resendUntil) {
			delete(s.codes, id)
		}
	}
	for id, item := range s.sessions {
		if !now.Before(item.Expires) {
			delete(s.sessions, id)
		}
	}
	for id, item := range s.oauthFlows {
		if !now.Before(item.expires) {
			delete(s.oauthFlows, id)
		}
	}
	for key, list := range s.attempts {
		if len(list) == 0 || now.Sub(list[len(list)-1]) >= 15*time.Minute {
			delete(s.attempts, key)
		}
	}
}

func (s *service) routes(static string) http.Handler {
	mux := http.NewServeMux()
	for _, path := range []string{"state", "totp", "confirm"} {
		mux.HandleFunc("POST /api/auth/factor/"+path, s.factor)
	}
	mux.HandleFunc("POST /internal/moderation/account", s.moderationAccount)
	mux.HandleFunc("GET /api/health", func(w http.ResponseWriter, r *http.Request) {
		respond(w, 200, map[string]string{"status": "ok", "authMode": "email_captcha"})
	})
	mux.HandleFunc("GET /api/auth/session", func(w http.ResponseWriter, r *http.Request) {
		s.mu.Lock()
		defer s.mu.Unlock()
		account := s.active(r)
		result := map[string]any{"account": publicAccount(account)}
		if account != nil && r.Header.Get(adminSurfaceHeader) == "1" {
			result["adminEmailUntil"] = s.sessions[s.hashToken(cookie(r, "line_session"))].Expires.UnixMilli()
		}
		respond(w, 200, result)
	})
	mux.HandleFunc("POST /api/auth/logout", func(w http.ResponseWriter, r *http.Request) {
		s.mu.Lock()
		defer s.mu.Unlock()
		delete(s.factors, s.hashToken(cookie(r, "line_factor")))
		s.putCookie(w, "line_factor", "", -1)
		key := s.hashToken(cookie(r, "line_session"))
		if _, found := s.sessions[key]; found {
			updated := maps.Clone(s.sessions)
			delete(updated, key)
			if err := s.saveSessions(updated); err != nil {
				reject(w, 503, "", "Не удалось завершить сеанс. Попробуйте ещё раз.")
				return
			}
		}
		s.putCookie(w, "line_session", "", -1)
		w.WriteHeader(204)
	})
	mux.HandleFunc("GET /api/auth/providers", providers)
	mux.HandleFunc("GET /api/account/phone", s.coachPhone)
	for _, action := range []string{"captcha", "send", "verify"} {
		mux.HandleFunc("POST /api/auth/phone/"+action, s.loginPhone)
	}
	mux.HandleFunc("POST /api/account/phone/captcha", s.coachPhone)
	mux.HandleFunc("POST /api/account/phone/send", s.coachPhone)
	mux.HandleFunc("POST /api/account/phone/verify", s.coachPhone)
	mux.HandleFunc("GET /api/auth/android/start", s.startAndroidGoogle)
	mux.HandleFunc("POST /api/auth/android/complete", s.redeemAndroidGoogle)
	mux.HandleFunc("POST /api/auth/oauth/{provider}/start", s.startOAuth)
	mux.HandleFunc("GET /api/auth/oauth/{provider}/callback", s.finishOAuth)
	mux.HandleFunc("POST /api/auth/captcha/create", s.createCaptcha)
	mux.HandleFunc("GET /api/auth/captcha/{id}/image", s.captchaImage)
	mux.HandleFunc("POST /api/auth/captcha/verify", s.verifyCaptcha)
	mux.HandleFunc("POST /api/account/email/start", s.linkEmail)
	mux.HandleFunc("POST /api/auth/email/resend", s.resendEmail)
	mux.HandleFunc("POST /api/auth/email/verify", s.verifyEmail)
	mux.HandleFunc("/api/", func(w http.ResponseWriter, r *http.Request) { reject(w, 404, "", "Запрос не найден.") })
	mux.Handle("/", authStatic(static))
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("X-Content-Type-Options", "nosniff")
		w.Header().Set("X-Frame-Options", "DENY")
		w.Header().Set("Content-Security-Policy", "frame-ancestors 'none'; object-src 'none'; base-uri 'self'")
		w.Header().Set("Referrer-Policy", "no-referrer")
		if strings.HasPrefix(r.URL.Path, "/api/") {
			w.Header().Set("Cache-Control", "no-store")
		}
		mux.ServeHTTP(w, r)
	})
}

func authStatic(dir string) http.HandlerFunc {
	return func(w http.ResponseWriter, r *http.Request) {
		if r.Method != http.MethodGet && r.Method != http.MethodHead {
			http.NotFound(w, r)
			return
		}
		name := strings.TrimPrefix(r.URL.Path, "/")
		if name == "" {
			name = "index.html"
		}
		if name != "index.html" {
			if !strings.HasPrefix(name, "assets/") {
				http.NotFound(w, r)
				return
			}
			for _, segment := range strings.Split(name, "/") {
				if segment == "" || strings.HasPrefix(segment, ".") {
					http.NotFound(w, r)
					return
				}
			}
			switch strings.ToLower(filepath.Ext(name)) {
			case ".js", ".css", ".svg", ".png", ".jpg", ".jpeg", ".webp", ".gif", ".ico", ".woff", ".woff2", ".ttf", ".mp3", ".mp4":
			default:
				http.NotFound(w, r)
				return
			}
		}
		file, err := os.OpenInRoot(dir, name)
		if err != nil {
			http.NotFound(w, r)
			return
		}
		defer file.Close()
		info, err := file.Stat()
		if err != nil || !info.Mode().IsRegular() {
			http.NotFound(w, r)
			return
		}
		http.ServeContent(w, r, name, info.ModTime(), file)
	}
}

func main() {
	syscall.Umask(0077)
	s, err := newService(env("ACCOUNT_STORE", "data/accounts.json"))
	if err != nil {
		log.Fatal(err)
	}
	server := &http.Server{Addr: "127.0.0.1:" + env("PORT", "3000"), Handler: s.routes(env("AUTH_STATIC_DIR", "dist")), ReadHeaderTimeout: 5 * time.Second, ReadTimeout: 20 * time.Second, WriteTimeout: 30 * time.Second, IdleTimeout: 60 * time.Second, MaxHeaderBytes: 32768}
	stop, cancel := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
	defer cancel()
	stopped := make(chan struct{})
	go func() {
		defer close(stopped)
		<-stop.Done()
		ctx, finish := context.WithTimeout(context.Background(), 25*time.Second)
		defer finish()
		if err := server.Shutdown(ctx); err != nil {
			log.Printf("auth graceful shutdown: %v", err)
			_ = server.Close()
		}
	}()
	log.Printf("auth listening on %s", server.Addr)
	if err = server.ListenAndServe(); err != nil && !errors.Is(err, http.ErrServerClosed) {
		log.Fatal(err)
	}
	cancel()
	<-stopped
}
