package main

import (
	"crypto/sha256"
	"encoding/base64"
	"html/template"
	"net/http"
	"regexp"
	"time"
)

type androidGrant struct {
	accountID, surface, challenge string
	expires                       time.Time
}

var androidChallengePattern = regexp.MustCompile("^[A-Za-z0-9_-]{43}$")

var androidReturnPage = template.Must(template.New("return").Parse(`<!doctype html><html lang="ru"><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><title>Свой темп</title><body><h1>Вход выполнен</h1><p><a id="open" href="{{.Intent}}">Вернуться в приложение</a></p><p><a href="{{.DeepLink}}">Открыть «Свой темп» напрямую</a></p><script>location.href=document.getElementById('open').href;</script></body></html>`))

// Called under s.mu after Google and the browser binding have been verified.
func (s *service) finishAndroidGoogle(w http.ResponseWriter, r *http.Request, flow oauthFlow, accountID string) {
	now := time.Now()
	for key, grant := range s.androidGrants {
		if !now.Before(grant.expires) {
			delete(s.androidGrants, key)
		}
	}
	if len(s.androidGrants) >= 3000 {
		reject(w, 429, "", "Попробуйте войти позже")
		return
	}
	if s.androidGrants == nil {
		s.androidGrants = make(map[string]androidGrant)
	}
	token := randomHex(32)
	s.androidGrants[s.hashToken(token)] = androidGrant{accountID, flow.surface, flow.androidChallenge, now.Add(2 * time.Minute)}
	role := "athlete"
	if flow.surface == "coach" || flow.surface == "coach-new" {
		role = "coach"
	}
	if flow.androidUnified {
		role = "app"
	}
	destination := "intent://oauth-return?code=" + token + "#Intent;scheme=svoytemp-" + role + ";package=ru.svoytemp." + role + ";end"
	w.Header().Set("Cache-Control", "no-store")
	w.Header().Set("Content-Type", "text/html; charset=utf-8")
	_ = androidReturnPage.Execute(w, struct{ Intent, DeepLink template.URL }{
		template.URL(destination),
		template.URL("svoytemp-" + role + "://oauth-return?code=" + token),
	})
}

func (s *service) redeemAndroidGoogle(w http.ResponseWriter, r *http.Request) {
	r.Body = http.MaxBytesReader(w, r.Body, 1024)
	if r.ParseForm() != nil {
		reject(w, 400, "", "Начните вход заново")
		return
	}
	token, verifier := r.PostForm.Get("code"), r.PostForm.Get("verifier")
	if !sessionTokenPattern.MatchString(token) || !androidChallengePattern.MatchString(verifier) {
		reject(w, 400, "", "Начните вход заново")
		return
	}
	digest := sha256.Sum256([]byte(verifier))
	challenge := base64.RawURLEncoding.EncodeToString(digest[:])
	s.mu.Lock()
	defer s.mu.Unlock()
	key := s.hashToken(token)
	grant, ok := s.androidGrants[key]
	if !ok || !time.Now().Before(grant.expires) || grant.surface != surfaceOf(r) || grant.challenge != challenge {
		reject(w, 403, "", "Ссылка для входа истекла. Начните вход заново.")
		return
	}
	delete(s.androidGrants, key)
	if s.startFactor(w, r, grant.accountID, false) {
		return
	}
	if err := s.signIn(w, r, grant.accountID); err != nil {
		reject(w, 503, "", "Не удалось сохранить сеанс. Попробуйте войти ещё раз.")
		return
	}
	http.Redirect(w, r, "/account#profile", 303)
}
