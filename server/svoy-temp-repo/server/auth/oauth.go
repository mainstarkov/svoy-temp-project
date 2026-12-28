package main

import (
	"context"
	"crypto/rand"
	"crypto/sha256"
	"encoding/base64"
	"encoding/json"
	"errors"
	"io"
	"net/http"
	"net/url"
	"strconv"
	"strings"
	"time"
)

type providerConfig struct{ prefix, authorization, token, scope string }

var providerConfigs = map[string]providerConfig{
	"google": {"GOOGLE", "https://accounts.google.com/o/oauth2/v2/auth", "https://oauth2.googleapis.com/token", "openid profile email"},
}

type oauthFlow struct {
	provider, surface, binding, verifier, accountID string
	androidChallenge                                string
	androidUnified                                  bool
	expires                                         time.Time
}

func (p providerConfig) enabled() bool {
	return p.prefix != "" && env(p.prefix+"_CLIENT_ID", "") != "" && env(p.prefix+"_CLIENT_SECRET", "") != ""
}
func providers(w http.ResponseWriter, r *http.Request) {
	respond(w, 200, map[string]any{"providers": []map[string]any{
		{"provider": "google", "available": providerConfigs["google"].enabled()},
	}})
}
func surfaceOrigin(surface string) string {
	defaultURL := env("APP_URL", "http://127.0.0.1:"+env("PORT", "3000"))
	var raw string
	switch surface {
	case "coach-new":
		raw = "https://trener.svtp.duckdns.org"
	case "athlete-new":
		raw = "https://athlete.svtp.duckdns.org"
	case "coach":
		raw = env("COACH_APP_URL", defaultURL)
	case "1":
		raw = env("ATHLETE_APP_URL", defaultURL)
	default:
		raw = defaultURL
	}
	parsed, err := url.Parse(raw)
	if err != nil || parsed.Host == "" || (parsed.Scheme != "https" && parsed.Scheme != "http") {
		return defaultURL
	}
	return parsed.Scheme + "://" + parsed.Host
}
func surfaceOf(r *http.Request) string {
	value := r.Header.Get("X-Aspart-House")
	switch value {
	case "coach", "1", "coach-new", "athlete-new":
		return value
	}
	return ""
}
func callbackURL(flow oauthFlow) string {
	return surfaceOrigin(flow.surface) + "/api/auth/oauth/" + flow.provider + "/callback"
}

func (s *service) startOAuth(w http.ResponseWriter, r *http.Request) {
	s.beginOAuth(w, r, "")
}
func (s *service) startAndroidGoogle(w http.ResponseWriter, r *http.Request) {
	challenge := r.URL.Query().Get("challenge")
	if !androidChallengePattern.MatchString(challenge) || surfaceOf(r) == "" {
		reject(w, 400, "", "Откройте вход из приложения")
		return
	}
	r.SetPathValue("provider", "google")
	s.beginOAuth(w, r, challenge)
}
func (s *service) beginOAuth(w http.ResponseWriter, r *http.Request, androidChallenge string) {
	provider := r.PathValue("provider")
	config := providerConfigs[provider]
	if !config.enabled() {
		reject(w, 503, "", "Этот способ входа пока не настроен.")
		return
	}
	var input struct {
		Link bool `json:"link"`
	}
	if androidChallenge == "" && !decode(w, r, &input) {
		return
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	if !s.allowedRequest(r) || len(s.oauthFlows) >= 3000 {
		reject(w, 429, "RATE_LIMITED", "Слишком много запросов. Попробуйте позже.")
		return
	}
	active := s.active(r)
	if androidChallenge == "" && (input.Link || active != nil) {
		reject(w, 409, "", "Выйдите из аккаунта перед новым входом.")
		return
	}
	verifier := make([]byte, 48)
	if _, err := rand.Read(verifier); err != nil {
		reject(w, 500, "", "Не удалось начать вход.")
		return
	}
	flow := oauthFlow{androidChallenge: androidChallenge, androidUnified: androidChallenge != "" && r.URL.Query().Get("app") == "unified", provider: provider, surface: surfaceOf(r), binding: randomHex(32), verifier: base64.RawURLEncoding.EncodeToString(verifier), expires: time.Now().Add(10 * time.Minute)}
	if active != nil {
		flow.accountID = active.ID
	}
	state := randomHex(32)
	s.oauthFlows[state] = flow
	s.putCookie(w, "line_oauth", flow.binding, 600)
	values := url.Values{"client_id": {env(config.prefix+"_CLIENT_ID", "")}, "redirect_uri": {callbackURL(flow)}, "state": {state}, "response_type": {"code"}, "scope": {config.scope}}
	if provider != "discord" {
		challenge := sha256.Sum256([]byte(flow.verifier))
		values.Set("code_challenge", base64.RawURLEncoding.EncodeToString(challenge[:]))
		values.Set("code_challenge_method", "S256")
	}
	if provider == "google" {
		values.Set("prompt", "select_account")
	}
	destination := config.authorization + "?" + values.Encode()
	if androidChallenge != "" {
		w.Header().Set("Referrer-Policy", "no-referrer")
		http.Redirect(w, r, destination, 303)
		return
	}
	respond(w, 200, map[string]string{"url": destination})
}

func (s *service) finishOAuth(w http.ResponseWriter, r *http.Request) {
	w.Header().Set("Referrer-Policy", "no-referrer")
	state := r.URL.Query().Get("state")
	provider := r.PathValue("provider")
	s.mu.Lock()
	flow, found := s.oauthFlows[state]
	if !providerConfigs[provider].enabled() || !found || flow.provider != provider || !time.Now().Before(flow.expires) ||
		surfaceOf(r) != flow.surface || cookie(r, "line_oauth") != flow.binding {
		s.mu.Unlock()
		http.Redirect(w, r, "/?auth=oauth_failed", 303)
		return
	}
	delete(s.oauthFlows, state)
	s.putCookie(w, "line_oauth", "", -1)
	accountID := func() string {
		if a := s.active(r); a != nil {
			return a.ID
		}
		return ""
	}
	valid := accountID() == flow.accountID
	s.mu.Unlock()

	returnToApp := func(status string) {
		path := "/"
		if flow.surface != "" {
			path = surfaceOrigin(flow.surface) + "/account"
		}
		http.Redirect(w, r, path+"?auth="+status, 303)
	}
	code := r.URL.Query().Get("code")
	if !valid || code == "" || len(code) > 2048 {
		returnToApp("oauth_failed")
		return
	}
	item, err := s.exchange(r, flow, code, state, r.URL.Query().Get("device_id"))
	if err != nil {
		returnToApp("oauth_failed")
		return
	}
	item.Email = cleanEmail(item.Email)
	s.mu.Lock()
	defer s.mu.Unlock()
	if accountID() != flow.accountID {
		returnToApp("oauth_failed")
		return
	}
	active := s.active(r)
	if flow.androidChallenge != "" {
		active = nil
	}
	complete := func(accountID, status string) {
		if flow.androidChallenge != "" {
			s.finishAndroidGoogle(w, r, flow, accountID)
			return
		}
		if s.startFactor(w, r, accountID, true) {
			return
		}
		if err := s.signIn(w, r, accountID); err != nil {
			returnToApp("unavailable")
			return
		}
		returnToApp(status)
	}
	emailOwner := s.byEmail(item.Email)
	matching := s.byIdentityKey(item.Key)
	if active != nil {
		returnToApp("oauth_failed")
		return
	}
	if matching != nil {
		if protected(r) && matching.Email == "" && item.Verified && item.Email != "" && emailOwner == nil {
			upgraded := *matching
			upgraded.Email = item.Email
			upgraded.Emails = []string{item.Email}
			upgraded.EmailVerified = true
			if s.saveAccount(upgraded) != nil {
				returnToApp("unavailable")
				return
			}
			complete(upgraded.ID, "signed_in")
			return
		}
		if protected(r) && (!item.Verified || item.Email == "" || emailOwner != matching) {
			returnToApp("email_unverified")
			return
		}
		complete(matching.ID, "signed_in")
		return
	}
	if !item.Verified || item.Email == "" {
		returnToApp("email_unverified")
		return
	}
	if emailOwner != nil {
		if len(emailOwner.Identities) != 0 || (item.Provider != "google" && item.Provider != "github") ||
			emailOwner.Email != item.Email || !emailOwner.EmailVerified {
			returnToApp("already_used")
			return
		}
		updated := *emailOwner
		updated.Identities = []identity{item}
		if s.saveAccount(updated) != nil {
			returnToApp("oauth_failed")
			return
		}
		complete(updated.ID, "signed_in")
		return
	}
	if len(s.accounts) >= 10000 {
		returnToApp("limit")
		return
	}
	username := strings.TrimSpace(item.Username)
	if !usernamePattern.MatchString(username) || s.usernameTaken(username) {
		username = "user_" + randomHex(7)
	}
	name := []rune(strings.TrimSpace(item.Name))
	if len(name) > 80 {
		name = name[:80]
	}
	first, last, _ := strings.Cut(strings.Join(strings.Fields(string(name)), " "), " ")
	if first == "" {
		first = username
	}
	result := account{ID: randomHex(12), profile: profile{FirstName: first, LastName: last, Username: username},
		Email: item.Email, EmailVerified: true, Emails: []string{item.Email}, Identities: []identity{item}, CreatedAt: time.Now().UTC().Format(time.RFC3339Nano)}
	if s.saveAccount(result) != nil {
		returnToApp("oauth_failed")
		return
	}
	complete(result.ID, "welcome")
}

var oauthClient = &http.Client{Timeout: 12 * time.Second, CheckRedirect: func(*http.Request, []*http.Request) error { return http.ErrUseLastResponse }}

func oauthRequest(ctx context.Context, method, target, authorization string, body url.Values, result any) error {
	var reader io.Reader
	if body != nil {
		reader = strings.NewReader(body.Encode())
	}
	request, err := http.NewRequestWithContext(ctx, method, target, reader)
	if err != nil {
		return err
	}
	request.Header.Set("Accept", "application/json")
	request.Header.Set("User-Agent", "SvoyTemp")
	if authorization != "" {
		request.Header.Set("Authorization", authorization)
	}
	if body != nil {
		request.Header.Set("Content-Type", "application/x-www-form-urlencoded")
	}
	response, err := oauthClient.Do(request)
	if err != nil {
		return err
	}
	defer response.Body.Close()
	if response.StatusCode < 200 || response.StatusCode >= 300 {
		return errors.New("provider rejected OAuth request")
	}
	decoder := json.NewDecoder(io.LimitReader(response.Body, 1<<20))
	decoder.UseNumber()
	return decoder.Decode(result)
}
func valueString(value any) string {
	if s, ok := value.(string); ok {
		return s
	}
	return ""
}
func stableID(value any) string {
	if s := valueString(value); s != "" {
		return s
	}
	if number, ok := value.(json.Number); ok {
		if integer, err := number.Int64(); err == nil && integer >= 0 {
			return strconv.FormatInt(integer, 10)
		}
	}
	return ""
}
func valueBool(value any) bool { v, _ := value.(bool); return v }

func exchangeOAuth(r *http.Request, flow oauthFlow, code, state, deviceID string) (identity, error) {
	ctx, cancel := context.WithTimeout(r.Context(), 25*time.Second)
	defer cancel()
	config := providerConfigs[flow.provider]
	fields := url.Values{"client_id": {env(config.prefix+"_CLIENT_ID", "")}, "client_secret": {env(config.prefix+"_CLIENT_SECRET", "")},
		"code": {code}, "redirect_uri": {callbackURL(flow)}, "grant_type": {"authorization_code"}}
	if flow.provider != "discord" {
		fields.Set("code_verifier", flow.verifier)
	}
	var token map[string]any
	if err := oauthRequest(ctx, "POST", config.token, "", fields, &token); err != nil {
		return identity{}, err
	}
	access := valueString(token["access_token"])
	if access == "" || token["error"] != nil {
		return identity{}, errors.New("invalid OAuth token response")
	}
	auth := "Bearer " + access
	result := identity{Provider: flow.provider}
	var user map[string]any
	var subject any
	var target string
	switch flow.provider {
	case "google":
		target = "https://openidconnect.googleapis.com/v1/userinfo"
	case "github":
		target = "https://api.github.com/user"
	case "discord":
		target = "https://discord.com/api/users/@me"
	default:
		return identity{}, errors.New("unavailable OAuth provider")
	}
	if err := oauthRequest(ctx, "GET", target, auth, nil, &user); err != nil {
		return identity{}, err
	}
	switch flow.provider {
	case "google":
		subject = user["sub"]
		result.Email = valueString(user["email"])
		result.Name = valueString(user["name"])
		result.Verified = valueBool(user["email_verified"]) && (strings.HasSuffix(strings.ToLower(result.Email), "@gmail.com") || valueString(user["hd"]) != "")
	case "github":
		subject = user["id"]
		result.Name = valueString(user["name"])
		result.Username = valueString(user["login"])
		var emails []struct {
			Email             string
			Primary, Verified bool
		}
		if err := oauthRequest(ctx, "GET", "https://api.github.com/user/emails", auth, nil, &emails); err != nil {
			return identity{}, err
		}
		for _, entry := range emails {
			if entry.Primary && entry.Verified {
				result.Email = entry.Email
				result.Verified = true
				break
			}
		}
	case "discord":
		subject = user["id"]
		result.Email = valueString(user["email"])
		result.Name = valueString(user["global_name"])
		result.Username = valueString(user["username"])
		result.Verified = valueBool(user["verified"])
	}
	id := stableID(subject)
	if id == "" || len(id) > 256 {
		return identity{}, errors.New("missing stable provider account ID")
	}
	result.Key = flow.provider + ":" + id
	return result, nil
}
