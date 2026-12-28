package main

import (
	"bytes"
	"crypto/hmac"
	"crypto/rand"
	"errors"
	"fmt"
	"image"
	"image/color"
	"image/draw"
	"image/png"
	"math/big"
	"net/http"
	"regexp"
	"strings"
	"time"
	"unicode/utf8"

	"golang.org/x/image/font"
	"golang.org/x/image/font/gofont/gobold"
	"golang.org/x/image/font/opentype"
	"golang.org/x/image/math/fixed"
)

type verification struct {
	id, email, intent, accountID string
	profile                      profile
	digest, png                  []byte
	expires, resendUntil         time.Time
	attempts                     int
	admin                        bool
}
type verificationInput struct {
	ID      string  `json:"challengeId"`
	Email   string  `json:"email"`
	Intent  string  `json:"intent"`
	Profile profile `json:"profile"`
	Code    string  `json:"code"`
}

var emailPattern = regexp.MustCompile(`^[^\s@]+@[^\s@]+\.[^\s@]{2,}$`)
var namePattern = regexp.MustCompile(`^[\pL' -]+$`)
var usernamePattern = regexp.MustCompile(`^[a-zA-Z][a-zA-Z0-9_]{2,31}$`)
var sixDigits = regexp.MustCompile(`^[0-9]{6}$`)
var challengePattern = regexp.MustCompile(`^[a-f0-9]{32}$`)

func cleanEmail(value string) string {
	value = strings.ToLower(strings.TrimSpace(value))
	if len(value) < 5 || len(value) > 254 || !emailPattern.MatchString(value) {
		return ""
	}
	return value
}
func cleanName(value string) string {
	value = strings.Join(strings.Fields(value), " ")
	if n := utf8.RuneCountInString(value); n < 2 || n > 50 || !namePattern.MatchString(value) {
		return ""
	}
	return value
}
func codeNumber() string {
	n, err := rand.Int(rand.Reader, big.NewInt(900000))
	if err != nil {
		panic("system randomness unavailable")
	}
	return fmt.Sprintf("%06d", 100000+n.Int64())
}

var adminCodePattern = regexp.MustCompile(`^[23456789ABCDEFGHJKLMNPQRSTUVWXYZ]{8}$`)

func verificationLimit(admin bool) int {
	if admin {
		return 3
	}
	return 5
}
func verificationFormat(admin bool, code string) bool {
	if admin {
		return adminCodePattern.MatchString(code)
	}
	return sixDigits.MatchString(code)
}

func adminCode() string {
	const alphabet = "23456789ABCDEFGHJKLMNPQRSTUVWXYZ"
	var code [8]byte
	for i := range code {
		n, err := rand.Int(rand.Reader, big.NewInt(int64(len(alphabet))))
		if err != nil {
			panic("system randomness unavailable")
		}
		code[i] = alphabet[n.Int64()]
	}
	return string(code[:])
}

func (s *service) checkAdminLogin(w http.ResponseWriter, r *http.Request, email string) bool {
	account := s.byEmail(email)
	if account != nil {
		for _, id := range strings.Split(r.Header.Get("X-Svoy-Admin-IDs"), ",") {
			if strings.TrimSpace(id) == account.ID {
				return true
			}
		}
	}
	reject(w, 403, "ADMIN_LOGIN_DENIED", "Вход для этого аккаунта недоступен.")
	return false
}

func (s *service) checkVerificationSurface(w http.ResponseWriter, r *http.Request, item *verification) bool {
	if item.admin != (r.Header.Get("X-Svoy-Admin-Surface") == "1") {
		reject(w, 403, "", "Начните вход заново на этой странице.")
		return false
	}
	return !item.admin || s.checkAdminLogin(w, r, item.email)
}

func renderCaptcha(code string) ([]byte, error) {
	width, height := max(252, len(code)*37+30), 82
	img := image.NewRGBA(image.Rect(0, 0, width, height))
	draw.Draw(img, img.Bounds(), image.NewUniform(color.RGBA{238, 244, 251, 255}), image.Point{}, draw.Src)
	noise := make([]byte, 800)
	if _, err := rand.Read(noise); err != nil {
		return nil, err
	}
	for i := 0; i < len(noise)-3; i += 4 {
		x, y := int(noise[i])%width, int(noise[i+1])%height
		c := color.RGBA{155 + noise[i+2]%65, 175 + noise[i+3]%60, 205, 255}
		for j := 0; j < 20; j++ {
			if (x+j)%3 != 0 {
				img.Set(x+j, y+j/3, c)
			}
		}
	}
	parsed, err := opentype.Parse(gobold.TTF)
	if err != nil {
		return nil, err
	}
	for i, symbol := range code {
		face, err := opentype.NewFace(parsed, &opentype.FaceOptions{Size: 34 + float64(noise[i]%9), DPI: 72, Hinting: font.HintingFull})
		if err != nil {
			return nil, err
		}
		drawer := font.Drawer{Dst: img, Src: image.NewUniform(color.RGBA{5 + noise[i+6]%18, 88 + noise[i+12]%30, 65, 255}),
			Face: face, Dot: fixed.P(17+i*37+int(noise[i+18]%8), 53+int(noise[i+24]%18)-8)}
		drawer.DrawString(string(symbol))
		if err = face.Close(); err != nil {
			return nil, err
		}
	}
	for i := 0; i < 8; i++ {
		c := color.RGBA{130, 154, 192, 255}
		for x := 0; x < width; x++ {
			y := (int(noise[32+i]) + x*(i+1)/13) % height
			if x%4 != 0 {
				img.Set(x, y, c)
			}
		}
	}
	var out bytes.Buffer
	if err = png.Encode(&out, img); err != nil {
		return nil, err
	}
	return out.Bytes(), nil
}

func (s *service) allowedRequest(r *http.Request) bool {
	s.sweep()
	return s.allow("request:"+clientKey(r), time.Minute, 0, 800, true)
}

func adminRegistration(w http.ResponseWriter, r *http.Request, intent string) bool {
	if r.Header.Get("X-Svoy-Admin-Surface") != "1" || intent == "login" {
		return false
	}
	reject(w, 403, "", "На этом сайте доступен только вход администратора.")
	return true
}

func (s *service) createCaptcha(w http.ResponseWriter, r *http.Request) {
	var input verificationInput
	if !decode(w, r, &input) {
		return
	}
	if adminRegistration(w, r, input.Intent) {
		return
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	if !s.allowedRequest(r) {
		reject(w, 429, "RATE_LIMITED", "Слишком много запросов. Повторите через минуту.")
		return
	}
	input.Email = cleanEmail(input.Email)
	if input.Email == "" {
		reject(w, 400, "INVALID_EMAIL", "Укажите корректный адрес электронной почты.")
		return
	}
	admin := r.Header.Get("X-Svoy-Admin-Surface") == "1"
	if admin {
		if !s.allow("admin-captcha:"+clientKey(r), 15*time.Minute, 0, 12, true) ||
			!s.allow("admin-email:"+input.Email, 15*time.Minute, 0, 4, true) {
			reject(w, 429, "RATE_LIMITED", "Попробуйте через 15 минут.")
			return
		}
		if !s.checkAdminLogin(w, r, input.Email) {
			return
		}
	}
	if input.Intent != "login" {
		input.Intent = "register"
		input.Profile.FirstName = cleanName(input.Profile.FirstName)
		input.Profile.LastName = cleanName(input.Profile.LastName)
		input.Profile.Username = strings.TrimLeft(strings.TrimSpace(input.Profile.Username), "@")
		if input.Profile.FirstName == "" || input.Profile.LastName == "" || !usernamePattern.MatchString(input.Profile.Username) {
			reject(w, 400, "INVALID_PROFILE", "Проверьте имя, фамилию и юзернейм перед продолжением.")
			return
		}
		if s.usernameTaken(input.Profile.Username) {
			reject(w, 409, "USERNAME_TAKEN", "Юзернейм уже занят. Выберите другой.")
			return
		}
	}
	if len(s.captchas) >= 3000 || !s.allow("captcha:"+input.Email, 15*time.Minute, 0, 25, true) {
		reject(w, 429, "SEND_LIMIT_EXCEEDED", "Слишком много обновлений капчи. Попробуйте позже.")
		return
	}
	id, code := randomHex(16), codeNumber()
	if admin {
		code = adminCode()
	}
	data, err := renderCaptcha(code)
	if err != nil {
		reject(w, 500, "", "Не удалось создать картинку.")
		return
	}
	for old, item := range s.captchas {
		if item.email == input.Email {
			delete(s.captchas, old)
		}
	}
	expires := time.Now().Add(5 * time.Minute)
	s.captchas[id] = &verification{id: id, email: input.Email, intent: input.Intent, profile: input.Profile, admin: admin, digest: s.hash("email-captcha:" + id + ":" + code), png: data, expires: expires}
	respond(w, 201, map[string]any{"challengeId": id, "email": input.Email, "expiresAt": expires.UnixMilli(), "ttlSeconds": 300,
		"maxAttempts": verificationLimit(admin), "attemptsRemaining": verificationLimit(admin), "imageUrl": "/api/auth/captcha/" + id + "/image"})
}
func (s *service) captchaImage(w http.ResponseWriter, r *http.Request) {
	id := r.PathValue("id")
	if !challengePattern.MatchString(id) {
		w.WriteHeader(400)
		return
	}
	s.mu.Lock()
	item := s.captchas[id]
	s.mu.Unlock()
	if item == nil || !time.Now().Before(item.expires) {
		w.WriteHeader(404)
		return
	}
	w.Header().Set("Content-Type", "image/png")
	_, _ = w.Write(item.png)
}

func (s *service) verifyCaptcha(w http.ResponseWriter, r *http.Request) {
	var input verificationInput
	if !decode(w, r, &input) {
		return
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	if !s.allowedRequest(r) {
		reject(w, 429, "RATE_LIMITED", "Повторите через минуту.")
		return
	}
	if !challengePattern.MatchString(input.ID) {
		reject(w, 400, "INVALID_CHALLENGE", "Проверка не найдена. Обновите картинку.")
		return
	}
	if cleanEmail(input.Email) == "" {
		reject(w, 400, "INVALID_EMAIL", "Некорректный адрес электронной почты.")
		return
	}
	input.Code = strings.TrimSpace(input.Code)
	item := s.captchas[input.ID]
	if item == nil {
		reject(w, 410, "CHALLENGE_CONSUMED_OR_MISSING", "Код устарел. Обновите картинку.")
		return
	}
	if cleanEmail(input.Email) != item.email {
		reject(w, 400, "EMAIL_MISMATCH", "Адрес почты изменился. Обновите проверку.")
		return
	}
	if !s.checkVerificationSurface(w, r, item) {
		return
	}
	input.Code = strings.ToUpper(input.Code)
	limit := verificationLimit(item.admin)
	if !verificationFormat(item.admin, input.Code) {
		reject(w, 400, "INVALID_CODE_FORMAT", "Проверьте формат символов с картинки.")
		return
	}
	if !hmac.Equal(item.digest, s.hash("email-captcha:"+item.id+":"+input.Code)) {
		item.attempts++
		if item.attempts >= limit {
			delete(s.captchas, item.id)
			respond(w, 429, map[string]any{"verified": false, "code": "ATTEMPTS_EXHAUSTED", "attemptsRemaining": 0, "error": "Попытки исчерпаны. Обновите картинку."})
			return
		}
		respond(w, 422, map[string]any{"verified": false, "code": "WRONG_CODE", "attemptsRemaining": limit - item.attempts, "error": "Код не совпал"})
		return
	}
	s.sendCode(w, r, item, nil, func() { delete(s.captchas, item.id) })
}

func (s *service) linkEmail(w http.ResponseWriter, r *http.Request) {
	reject(w, 409, "", "Для входа используется один адрес почты.")
}

func (s *service) resendEmail(w http.ResponseWriter, r *http.Request) {
	var input verificationInput
	if !decode(w, r, &input) {
		return
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	if !s.allowedRequest(r) {
		reject(w, 429, "RATE_LIMITED", "Повторите через минуту.")
		return
	}
	item := s.codes[input.ID]
	if item == nil || !time.Now().Before(item.resendUntil) {
		reject(w, 410, "RESEND_EXPIRED", "Сеанс проверки истёк. Начните вход заново.")
		return
	}
	if item.accountID != "" {
		if active := s.active(r); active == nil || active.ID != item.accountID {
			reject(w, 401, "", "Войдите в свой профиль заново.")
			return
		}
	}
	s.sendCode(w, r, item, item, nil)
}

// sendCode releases the service lock during delivery and reacquires it before returning.
func (s *service) sendCode(w http.ResponseWriter, r *http.Request, item, previous *verification, after func()) {
	if adminRegistration(w, r, item.intent) || !s.checkVerificationSurface(w, r, item) {
		return
	}
	if s.sending[item.email] {
		reject(w, 429, "MAIL_BUSY", "Письмо уже отправляется. Подождите.")
		return
	}
	if len(s.codes) >= 3000 {
		reject(w, 429, "MAIL_LIMIT", "Слишком много запросов.")
		return
	}
	rules := []struct {
		key      string
		cooldown time.Duration
		limit    int
	}{
		{"mail-email:" + item.email, time.Minute, 3}, {"mail-ip:" + clientKey(r), 0, 120}, {"mail-all", 0, 180},
	}
	for _, rule := range rules {
		if !s.allow(rule.key, 15*time.Minute, rule.cooldown, rule.limit, false) {
			reject(w, 429, "MAIL_LIMIT", "Попробуйте отправить письмо позже.")
			return
		}
	}
	for _, rule := range rules {
		s.allow(rule.key, 15*time.Minute, rule.cooldown, rule.limit, true)
	}
	id := randomHex(16)
	if previous != nil {
		id = previous.id
	}
	nextCode := codeNumber
	if item.admin {
		if !s.allow("admin-mail:"+item.email, 15*time.Minute, time.Minute, 2, true) {
			reject(w, 429, "MAIL_LIMIT", "Попробуйте отправить письмо позже.")
			return
		}
		nextCode = adminCode
	}
	otp := nextCode()
	digest := s.hash("email-otp:" + id + ":" + otp)
	for previous != nil && hmac.Equal(digest, previous.digest) {
		otp = nextCode()
		digest = s.hash("email-otp:" + id + ":" + otp)
	}
	s.sending[item.email] = true
	var err error
	func() {
		s.mu.Unlock()
		defer s.mu.Lock()
		surface := r.Header.Get("X-Aspart-House")
		if item.admin {
			surface = "admin"
		}
		err = s.deliver(item.email, otp, surface)
	}()
	delete(s.sending, item.email)
	if errors.Is(err, errMailThrottled) {
		reject(w, 429, "MAIL_LIMIT", "Почтовый сервис временно ограничил отправку. Попробуйте позже.")
		return
	}
	if errors.Is(err, errMailUnconfigured) {
		reject(w, 503, "MAIL_UNCONFIGURED", "Отправка писем пока не настроена на сервере.")
		return
	}
	if err != nil {
		reject(w, 502, "MAIL_DELIVERY_FAILED", "Не удалось отправить письмо. Попробуйте позже.")
		return
	}
	for old, existing := range s.codes {
		if existing.email == item.email {
			delete(s.codes, old)
		}
	}
	if after != nil {
		after()
	}
	now := time.Now()
	deadline := now.Add(30 * time.Minute)
	if previous != nil {
		deadline = previous.resendUntil
	}
	expires := now.Add(5 * time.Minute)
	s.codes[id] = &verification{id: id, email: item.email, intent: item.intent, profile: item.profile, admin: item.admin, accountID: item.accountID, digest: digest, expires: expires, resendUntil: deadline}
	respond(w, 201, map[string]any{"mailChallenge": map[string]any{"challengeId": id, "email": item.email, "expiresAt": expires.UnixMilli(),
		"maxAttempts": verificationLimit(item.admin), "attemptsRemaining": verificationLimit(item.admin), "resendAt": now.Add(time.Minute).UnixMilli()}})
}

func (s *service) verifyEmail(w http.ResponseWriter, r *http.Request) {
	var input verificationInput
	if !decode(w, r, &input) {
		return
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	if !s.allowedRequest(r) {
		reject(w, 429, "RATE_LIMITED", "Слишком много попыток. Повторите через минуту.")
		return
	}
	item := s.codes[input.ID]
	if item == nil || !time.Now().Before(item.expires) {
		reject(w, 410, "EXPIRED", "Код истёк или уже использован. Запросите новое письмо.")
		return
	}
	if adminRegistration(w, r, item.intent) || !s.checkVerificationSurface(w, r, item) {
		return
	}
	active := s.active(r)
	if item.accountID != "" && (active == nil || active.ID != item.accountID) {
		reject(w, 401, "", "Войдите в свой профиль заново.")
		return
	}
	if s.sending[item.email] {
		reject(w, 409, "MAIL_BUSY", "Дождитесь отправки нового письма.")
		return
	}
	limit := verificationLimit(item.admin)
	if item.attempts >= limit {
		reject(w, 429, "ATTEMPTS_EXHAUSTED", "Попытки закончились. Запросите новое письмо.")
		return
	}
	input.Code = strings.ToUpper(strings.TrimSpace(input.Code))
	if !verificationFormat(item.admin, input.Code) {
		reject(w, 400, "INVALID_CODE_FORMAT", "Проверьте формат кода из письма.")
		return
	}
	if !hmac.Equal(item.digest, s.hash("email-otp:"+item.id+":"+input.Code)) {
		item.attempts++
		respond(w, 422, map[string]any{"verified": false, "code": "WRONG_CODE", "attemptsRemaining": limit - item.attempts, "error": "Код из письма не совпал."})
		return
	}
	var result account
	status := 200
	switch item.intent {
	case "login":
		account := s.byEmail(item.email)
		if account == nil {
			reject(w, 404, "ACCOUNT_NOT_FOUND", "Аккаунт не найден.")
			return
		}
		result = *account
	case "register":
		if s.byEmail(item.email) != nil || s.usernameTaken(item.profile.Username) {
			reject(w, 409, "", "Этот email или юзернейм уже используется.")
			return
		}
		if len(s.accounts) >= 10000 {
			reject(w, 503, "", "Регистрация временно недоступна.")
			return
		}
		result = account{ID: randomHex(12), profile: item.profile, Email: item.email, EmailVerified: true, Emails: []string{item.email}, Identities: []identity{}, CreatedAt: time.Now().UTC().Format(time.RFC3339Nano)}
		status = 201
	default:
		reject(w, 400, "", "Некорректный запрос.")
		return
	}
	if item.intent != "login" && s.saveAccount(result) != nil {
		reject(w, 500, "", "Не удалось сохранить изменения.")
		return
	}
	delete(s.codes, item.id)
	if !item.admin && s.startFactor(w, r, result.ID, false) {
		return
	}
	if err := s.createSession(w, r, result.ID, item.admin); err != nil {
		reject(w, 503, "", "Не удалось сохранить сеанс. Попробуйте войти ещё раз.")
		return
	}
	respond(w, status, map[string]any{"verified": true, "account": publicAccount(&result)})
}
