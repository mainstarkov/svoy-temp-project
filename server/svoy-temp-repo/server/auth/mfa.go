package main

import (
	"bytes"
	"crypto/aes"
	"crypto/cipher"
	"encoding/base32"
	"encoding/base64"
	"image/png"
	"net/http"
	"strings"
	"time"

	"github.com/pquerna/otp"
	"github.com/pquerna/otp/hotp"
	"github.com/pquerna/otp/totp"
)

// A pending email proof is intentionally neither a session nor a durable credential.
// Bind it to the original surface and invalidate it on any concurrent factor change.
type factorFlow struct {
	id, surface, phone, box, secret string
	until                           time.Time
	phoneOK, totpOK                 bool
}

func protected(r *http.Request) bool {
	return surfaceOf(r) != "" && r.Header.Get(adminSurfaceHeader) != "1"
}
func (f *factorFlow) coach() bool        { return strings.HasPrefix(f.surface, "coach") }
func (f *factorFlow) phoneAllowed() bool { return f.phone != "" || f.box == "" || f.totpOK }
func (s *service) byFactorID(id string) *account {
	for i := range s.accounts {
		if s.accounts[i].ID == id {
			return &s.accounts[i]
		}
	}
	return nil
}
func (s *service) startFactor(w http.ResponseWriter, r *http.Request, id string, redirect bool) bool {
	if !protected(r) {
		return false
	}
	a := s.byFactorID(id)
	s.sweep()
	if a == nil || !a.EmailVerified || len(s.factors) >= 3000 {
		if redirect {
			http.Redirect(w, r, surfaceOrigin(surfaceOf(r))+"/account?auth=unavailable", 303)
			return true
		}
		reject(w, 403, "", "Повторите вход по почте.")
		return true
	}
	token := randomHex(32)
	delete(s.factors, s.hashToken(cookie(r, "line_factor")))
	f := &factorFlow{id: id, surface: surfaceOf(r), phone: a.VerifiedPhone, box: a.TOTPBox, until: time.Now().Add(10 * time.Minute)}
	s.factors[s.hashToken(token)] = f
	s.putCookie(w, "line_factor", token, 600)
	if redirect {
		http.Redirect(w, r, surfaceOrigin(f.surface)+"/account?auth=second_factor", 303)
	} else {
		f.state(w)
	}
	return true
}
func (f *factorFlow) state(w http.ResponseWriter) {
	mask := ""
	if len(f.phone) >= 4 {
		mask = "+7 ••• ••• " + f.phone[len(f.phone)-4:]
	}
	respond(w, 200, map[string]any{"mfa": true, "coach": f.coach(), "masked": mask, "phone": f.phoneAllowed(), "totp": !f.coach() || !f.phoneAllowed(), "enroll": f.box == "", "phoneFirst": f.phone != "" && !f.phoneOK && f.box == ""})
}
func (s *service) pending(r *http.Request) (string, *factorFlow, *account) {
	key := s.hashToken(cookie(r, "line_factor"))
	f := s.factors[key]
	if !protected(r) || f == nil || f.surface != surfaceOf(r) || !time.Now().Before(f.until) {
		return "", nil, nil
	}
	a := s.byFactorID(f.id)
	if a == nil || a.VerifiedPhone != f.phone || a.TOTPBox != f.box {
		return "", nil, nil
	}
	return key, f, a
}
func expiredFactor(w http.ResponseWriter) {
	reject(w, 410, "MFA_EXPIRED", "Начните вход заново. Подтверждение почты действует 10 минут.")
}
func (s *service) finishFactor(w http.ResponseWriter, r *http.Request, key, id, method string) {
	delete(s.factors, key)
	s.putCookie(w, "line_factor", "", -1)
	if s.issueSession(w, r, id, false, method) != nil {
		reject(w, 503, "", "Не удалось сохранить сеанс.")
		return
	}
	respond(w, 200, map[string]bool{"verified": true})
}
func (s *service) factor(w http.ResponseWriter, r *http.Request) {
	s.mu.Lock()
	defer s.mu.Unlock()
	var input struct {
		Code string `json:"code"`
	}
	if !decode(w, r, &input) {
		return
	}
	key, f, a := s.pending(r)
	if f == nil {
		expiredFactor(w)
		return
	}
	if !s.allowedRequest(r) || !s.allow("factor:"+key, time.Minute, 0, 20, true) {
		reject(w, 429, "", "Подождите минуту.")
		return
	}
	if r.URL.Path == "/api/auth/factor/state" {
		f.state(w)
		return
	}
	if f.coach() && f.phoneAllowed() || f.box == "" && f.phone != "" && !f.phoneOK {
		reject(w, 403, "", "Сначала подтвердите телефон.")
		return
	}
	if env("SESSION_SECRET", "") == "" {
		reject(w, 503, "", "Google Authenticator временно недоступен.")
		return
	}
	block, err := aes.NewCipher(s.hash("authenticator-key-v1"))
	if err != nil {
		reject(w, 503, "", "Ошибка настройки проверки.")
		return
	}
	gcm, err := cipher.NewGCMWithRandomNonce(block)
	if err != nil {
		reject(w, 503, "", "Ошибка настройки проверки.")
		return
	}
	if r.URL.Path == "/api/auth/factor/totp" {
		if f.box != "" {
			respond(w, 200, map[string]bool{"enroll": false})
			return
		}
		raw, _ := base32.StdEncoding.WithPadding(base32.NoPadding).DecodeString(f.secret)
		k, err := totp.Generate(totp.GenerateOpts{Issuer: "Свой темп", AccountName: a.Email, SecretSize: 20, Secret: raw})
		if err != nil {
			reject(w, 503, "", "Не удалось создать ключ.")
			return
		}
		img, err := k.Image(300, 300)
		var buf bytes.Buffer
		if err != nil || png.Encode(&buf, img) != nil {
			reject(w, 503, "", "Не удалось создать QR-код.")
			return
		}
		if f.secret == "" { // Preserve the same key across redraws.
			f.secret = k.Secret()
		}
		respond(w, 200, map[string]any{"secret": f.secret, "qr": base64.StdEncoding.EncodeToString(buf.Bytes())})
		return
	}
	secret := f.secret
	if f.box != "" {
		data, err := base64.RawStdEncoding.DecodeString(f.box)
		if err != nil || len(data) < gcm.Overhead() {
			reject(w, 503, "", "Ошибка чтения ключа.")
			return
		}
		clear, err := gcm.Open(nil, nil, data, []byte(f.id))
		if err != nil {
			reject(w, 503, "", "Не удалось проверить ключ.")
			return
		}
		secret = string(clear)
	}
	if secret == "" {
		reject(w, 400, "", "Сначала подключите Google Authenticator.")
		return
	}
	if !s.allow("totp:"+f.id, 10*time.Minute, 0, 6, false) {
		reject(w, 429, "", "Повторите вход через 10 минут.")
		return
	}
	now := time.Now().Unix() / 30
	for _, step := range []int64{now, now - 1, now + 1} {
		if step <= a.LastTOTP {
			continue
		}
		ok, err := hotp.ValidateCustom(input.Code, uint64(step), secret, hotp.ValidateOpts{Digits: otp.DigitsSix, Algorithm: otp.AlgorithmSHA1})
		if err != nil || !ok {
			continue
		}
		next := *a
		next.LastTOTP = step
		if f.box == "" {
			next.TOTPBox = base64.RawStdEncoding.EncodeToString(gcm.Seal(nil, nil, []byte(secret), []byte(f.id)))
		}
		if s.saveAccount(next) != nil {
			reject(w, 503, "", "Не удалось сохранить подтверждение.")
			return
		}
		if f.coach() {
			f.totpOK = true
			f.state(w)
			return
		}
		s.finishFactor(w, r, key, f.id, "totp")
		return
	}
	s.allow("totp:"+f.id, 10*time.Minute, 0, 6, true)
	reject(w, 422, "", "Код неверный или уже использован. Попробуйте новый код.")
}
