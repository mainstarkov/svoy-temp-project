package main

import (
	"crypto/hmac"
	"encoding/base64"
	"net/http"
	"time"
)

// Phone proof is only available after a verified email on the same surface.
func (s *service) loginPhone(w http.ResponseWriter, r *http.Request) {
	s.mu.Lock()
	defer s.mu.Unlock()
	key, f, a := s.pending(r)
	if f == nil {
		expiredFactor(w)
		return
	}
	if !f.phoneAllowed() {
		reject(w, 403, "", "Подтвердите вход в Google Authenticator.")
		return
	}
	if !s.allowedRequest(r) {
		reject(w, 429, "", "Попробуйте позже.")
		return
	}
	var input phoneInput
	if !decode(w, r, &input) {
		return
	}
	now := time.Now()
	for id, ch := range s.phoneChallenges {
		if !now.Before(ch.Expires) {
			delete(s.phoneChallenges, id)
		}
	}
	if r.URL.Path == "/api/auth/phone/captcha" {
		if !validPhoneMethod(w, input) {
			return
		}
		number := normalizePhone(input.Number)
		if f.phone != "" && number != f.phone {
			reject(w, 403, "", "Введите номер, привязанный к аккаунту.")
			return
		}
		if owner := s.phoneOwner(number); number != "" && owner != "" && owner != f.id {
			reject(w, 409, "", "Этот номер недоступен для привязки.")
			return
		}
		if number == "" {
			reject(w, 400, "", "Введите российский номер в формате +7.")
			return
		}
		if len(s.phoneChallenges) >= 3000 || !s.allow("login-phone-user:"+f.id, 15*time.Minute, 0, 10, true) || !s.allow("login-phone:"+clientKey(r), 15*time.Minute, 0, 160, true) {
			reject(w, 429, "", "Слишком много попыток.")
			return
		}
		id, code := randomHex(16), codeNumber()
		png, err := renderCaptcha(code)
		if err != nil {
			reject(w, 500, "", "Не удалось создать капчу.")
			return
		}
		s.phoneChallenges[id] = &phoneChallenge{Login: true, Factor: key, AccountID: f.id, Setup: input.Setup && !f.coach() && f.box == "", Number: number, Stage: "captcha", Expires: now.Add(5 * time.Minute), Digest: s.hash("phone-captcha:" + id + ":" + code), Paid: input.Paid, SMS: input.SMS || (!input.Paid && !input.CallCheck)}
		respond(w, 201, map[string]any{"challengeId": id, "image": base64.StdEncoding.EncodeToString(png)})
		return
	}
	ch := s.phoneChallenges[input.ID]
	stage := "sms"
	if r.URL.Path == "/api/auth/phone/send" {
		stage = "captcha"
	}
	if ch == nil || !ch.Login || ch.Factor != key || ch.AccountID != f.id || ch.Stage != stage {
		reject(w, 410, "", "Запросите новый код.")
		return
	}
	if ch.CheckID != "" {
		if stage != "sms" || !s.confirmCall(w, input.ID, ch, now) {
			return
		}
	} else if !hmac.Equal(ch.Digest, s.hash("phone-"+stage+":"+input.ID+":"+input.Code)) {
		ch.Attempts++
		if ch.Attempts >= 3 {
			delete(s.phoneChallenges, input.ID)
		}
		reject(w, 422, "", "Код не совпал.")
		return
	}
	delete(s.phoneChallenges, input.ID)
	if _, current, latest := s.pending(r); current != f {
		expiredFactor(w)
		return
	} else {
		a = latest
	}
	if owner := s.phoneOwner(ch.Number); owner != "" && owner != f.id {
		reject(w, 409, "", "Номер уже используется.")
		return
	}
	if stage == "captcha" {
		if !s.smsEnabled() && s.deliverSMS == nil {
			reject(w, 503, "", "Проверка телефона недоступна.")
			return
		}
		if !s.allow("phone-proof:"+f.id, 10*time.Minute, 20*time.Second, 5, true) {
			reject(w, 429, "", "Подождите перед повторной отправкой.")
			return
		}
		s.issuePhoneSMS(w, input.ID, ch, now, clientKey(r))
		return
	}
	if a.VerifiedPhone == "" {
		next := *a
		next.VerifiedPhone = ch.Number
		if s.saveAccount(next) != nil {
			reject(w, 503, "", "Не удалось привязать телефон.")
			return
		}
		f.phone = ch.Number
	}
	if ch.Setup {
		f.phoneOK = true
		f.state(w)
		return
	}
	s.finishFactor(w, r, key, a.ID, "phone")
}
