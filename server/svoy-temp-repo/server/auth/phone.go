package main

import (
	"crypto/hmac"
	"crypto/sha256"
	"encoding/base64"
	"encoding/hex"
	"encoding/json"
	"errors"
	"io"
	"log"
	"net"
	"net/http"
	"net/url"
	"os"
	"regexp"
	"strconv"
	"strings"
	"time"
)

const phoneTTL = 10 * time.Minute
const dailyPhoneLimit = 5

var russianPhone = regexp.MustCompile(`^7[0-9]{10}$`)
var phoneFormatting = strings.NewReplacer("+", "", " ", "", "-", "", "(", "", ")", "")

func normalizePhone(raw string) string {
	number := phoneFormatting.Replace(strings.TrimSpace(raw))
	if len(number) == 11 && number[0] == '8' {
		number = "7" + number[1:]
	}
	if !russianPhone.MatchString(number) {
		return ""
	}
	return number
}

type phoneChallenge struct {
	Factor                   string
	Setup                    bool
	Login                    bool
	AccountID, Number, Stage string
	Digest                   []byte
	Expires                  time.Time
	Attempts                 int
	CodeLength               int
	CheckID                  string
	LastCheck                time.Time
	Checking                 bool
	Transfer                 bool
	Paid                     bool
	SMS                      bool
}

type phoneQuota struct {
	Date     string         `json:"date"`
	Accounts map[string]int `json:"accounts"`
	Numbers  map[string]int `json:"numbers"`
	Total    int            `json:"total"`
}

type phoneInput struct {
	Setup     bool   `json:"setup"`
	Number    string `json:"number"`
	ID        string `json:"challengeId"`
	Code      string `json:"code"`
	Transfer  bool   `json:"transfer"`
	Paid      bool   `json:"paid"`
	SMS       bool   `json:"sms"`
	CallCheck bool   `json:"callCheck"`
}

func smsAeroConfigured() bool {
	return env("SMSAERO_EMAIL", "") != "" && env("SMSAERO_API_KEY", "") != "" && env("SMSAERO_SIGN", "") != ""
}

func sendSMSAero(number, code string) error {
	if !smsAeroConfigured() {
		return errors.New("SMS provider not configured")
	}
	values := url.Values{
		"number": {number},
		"text":   {"Свой темп: код " + code + ". Никому не сообщайте код."},
		"sign":   {env("SMSAERO_SIGN", "")},
	}
	req, err := http.NewRequest(http.MethodPost, "https://gate.smsaero.ru/v2/sms/send", strings.NewReader(values.Encode()))
	if err != nil {
		return err
	}
	req.SetBasicAuth(env("SMSAERO_EMAIL", ""), env("SMSAERO_API_KEY", ""))
	req.Header.Set("Content-Type", "application/x-www-form-urlencoded")
	client := &http.Client{Timeout: 8 * time.Second, CheckRedirect: func(*http.Request, []*http.Request) error {
		return http.ErrUseLastResponse
	}}
	res, err := client.Do(req)
	if err != nil {
		return errors.New("SMS provider response unavailable")
	}
	defer res.Body.Close()
	var result struct{ Success bool }
	if res.StatusCode != 200 || json.NewDecoder(io.LimitReader(res.Body, 8192)).Decode(&result) != nil || !result.Success {
		return errors.New("SMS provider did not accept message")
	}
	return nil
}

type callCheckResponse struct {
	Status      string          `json:"status"`
	StatusCode  json.RawMessage `json:"status_code"`
	CheckID     string          `json:"check_id"`
	CallPhone   string          `json:"call_phone"`
	CallPhone2  string          `json:"call_phone2"`
	CheckStatus json.RawMessage `json:"check_status"`
}

func smsRUCallCheck(path string, values url.Values) (callCheckResponse, error) {
	var result callCheckResponse
	values.Set("api_id", env("SMSRU_API_ID", ""))
	values.Set("json", "1")
	endpoint := "https://sms.ru/callcheck/" + path
	method := http.MethodPost
	var body io.Reader = strings.NewReader(values.Encode())
	if path == "status" {
		endpoint += "?" + values.Encode()
		method = http.MethodGet
		body = nil
	}
	req, err := http.NewRequest(method, endpoint, body)
	if err != nil {
		return result, errors.New("call provider request failed")
	}
	req.Header.Set("Content-Type", "application/x-www-form-urlencoded")
	client := &http.Client{Timeout: 8 * time.Second, CheckRedirect: func(*http.Request, []*http.Request) error { return http.ErrUseLastResponse }}
	res, err := client.Do(req)
	if err != nil {
		return result, errors.New("call provider unavailable")
	}
	defer res.Body.Close()
	decodeErr := json.NewDecoder(io.LimitReader(res.Body, 8192)).Decode(&result)
	if res.StatusCode != 200 || decodeErr != nil || result.Status != "OK" || providerCode(result.StatusCode) != "100" {
		log.Printf("phone callcheck %s: http=%d decoded=%t status=%q code=%q check_status=%q", path, res.StatusCode, decodeErr == nil, result.Status, providerCode(result.StatusCode), providerCode(result.CheckStatus))
		return result, errors.New("call provider rejected request")
	}
	return result, nil
}

// The provider can encode status values as JSON numbers or strings.
func providerCode(raw json.RawMessage) string {
	var value string
	if json.Unmarshal(raw, &value) == nil {
		return value
	}
	var number json.Number
	if json.Unmarshal(raw, &number) == nil {
		return number.String()
	}
	return ""
}

func smsRUBalance() (float64, error) {
	values := url.Values{"api_id": {env("SMSRU_API_ID", "")}, "json": {"1"}}
	client := &http.Client{Timeout: 5 * time.Second, CheckRedirect: func(*http.Request, []*http.Request) error { return http.ErrUseLastResponse }}
	res, err := client.PostForm("https://sms.ru/my/balance", values)
	if err != nil {
		return 0, errors.New("balance unavailable")
	}
	defer res.Body.Close()
	var result struct {
		Status  string
		Balance float64
	}
	if res.StatusCode != 200 || json.NewDecoder(io.LimitReader(res.Body, 8192)).Decode(&result) != nil || result.Status != "OK" {
		return 0, errors.New("balance rejected")
	}
	return result.Balance, nil
}

type smsRUMessageResponse struct {
	Status     string          `json:"status"`
	StatusCode json.RawMessage `json:"status_code"`
	SMS        map[string]struct {
		Status     string          `json:"status"`
		StatusCode json.RawMessage `json:"status_code"`
		Cost       *float64        `json:"cost"`
		Count      int             `json:"sms"`
		ID         string          `json:"sms_id"`
	} `json:"sms"`
}

func smsSender() (string, error) {
	// When no specific name is configured, SMS.RU resolves the account's
	// default sender. Validate that route for this recipient via sms/cost.
	selected := strings.TrimSpace(env("SMSRU_SENDER", ""))
	if selected == "" {
		return "", nil
	}
	client := &http.Client{Timeout: 4 * time.Second, CheckRedirect: func(*http.Request, []*http.Request) error { return http.ErrUseLastResponse }}
	res, err := client.PostForm("https://sms.ru/my/senders", url.Values{"api_id": {env("SMSRU_API_ID", "")}, "json": {"1"}})
	if err != nil {
		return "", errors.New("sender lookup unavailable")
	}
	defer res.Body.Close()
	var result struct {
		Status  string
		Senders []string
	}
	if res.StatusCode != 200 || json.NewDecoder(io.LimitReader(res.Body, 16384)).Decode(&result) != nil || result.Status != "OK" {
		return "", errors.New("sender lookup failed")
	}
	for _, name := range result.Senders {
		if name == selected {
			return name, nil
		}
	}
	return "", &phoneProviderError{Code: "221"}
}
func smsRUMessage(action, number, code, ip, sender string) (smsRUMessageResponse, error) {
	var result smsRUMessageResponse
	values := url.Values{"api_id": {env("SMSRU_API_ID", "")}, "to": {number}, "msg": {code + " — код подтверждения телефона в Свой темп"}, "json": {"1"}}
	if sender != "" {
		values.Set("from", sender)
	}
	if action == "send" {
		values.Set("ttl", "10")
		address := net.ParseIP(ip)
		if address != nil && !address.IsPrivate() && !address.IsLoopback() && !address.IsUnspecified() {
			values.Set("ip", ip)
		}
	}
	// Keep the full sequence below the 30s reverse proxy deadline.
	timeout := 6 * time.Second
	if action == "send" {
		timeout = 10 * time.Second
	}
	client := &http.Client{Timeout: timeout, CheckRedirect: func(*http.Request, []*http.Request) error { return http.ErrUseLastResponse }}
	res, err := client.PostForm("https://sms.ru/sms/"+action, values)
	if err != nil {
		return result, errors.New("SMS provider unavailable")
	}
	defer res.Body.Close()
	if res.StatusCode != 200 || json.NewDecoder(io.LimitReader(res.Body, 8192)).Decode(&result) != nil {
		return result, errors.New("SMS provider response invalid")
	}
	entry := result.SMS[number]
	if result.Status != "OK" || entry.Status != "OK" || providerCode(entry.StatusCode) != "100" {
		log.Printf("phone SMS %s rejected: status=%q code=%q recipient_code=%q", action, result.Status, providerCode(result.StatusCode), providerCode(entry.StatusCode))
		code := providerCode(entry.StatusCode)
		if code == "" {
			code = providerCode(result.StatusCode)
		}
		if code == "" || code == "100" {
			return result, errors.New("SMS provider response incomplete")
		}
		return result, &phoneProviderError{Code: code}
	}
	if action == "send" && strings.TrimSpace(entry.ID) == "" {
		return result, errors.New("SMS provider did not confirm acceptance")
	}
	return result, nil
}

type phoneProviderError struct{ Code string }

func (e *phoneProviderError) Error() string {
	return "SMS.RU отказал в запросе (код " + e.Code + ")"
}

func phoneProviderMessage(err error, fallback string) string {
	var provider *phoneProviderError
	if !errors.As(err, &provider) {
		return fallback
	}
	switch provider.Code {
	case "221":
		return "SMS.RU не подтвердил имя отправителя. Сообщите поддержке и выберите другой способ."
	case "222":
		return "Оператор не одобрил шаблон SMS. Выберите другой способ."
	case "200":
		return "Не удалось подключиться к SMS.RU. Сообщите поддержке."
	case "206":
		return "Исчерпан дневной лимит сервиса SMS.RU. Выберите другой способ."
	case "505":
		return "SMS.RU ограничил отправку из этой сети. Выберите другой способ проверки."
	case "204":
		return "SMS недоступно: оператор номера не подключён у отправителя SMS.RU."
	case "201":
		return "Недостаточно средств на балансе SMS.RU."
	case "230", "231", "232", "233":
		return "SMS.RU временно ограничил запросы на этот номер. Попробуйте позже."
	case "202":
		return "SMS.RU не может доставить код на этот номер."
	case "220":
		return "SMS.RU временно недоступен. Попробуйте позже."
	default:
		if provider.Code != "" {
			return "SMS.RU отклонил запрос (код " + provider.Code + ")."
		}
		return fallback
	}
}

func requestFlashCall(number, ip string) (string, error) {
	address := net.ParseIP(ip)
	if address == nil || address.IsPrivate() || address.IsLoopback() || address.IsUnspecified() {
		ip = "-1"
	}
	values := url.Values{"api_id": {env("SMSRU_API_ID", "")}, "phone": {number}, "ip": {ip}}
	req, err := http.NewRequest(http.MethodPost, "https://sms.ru/code/call", strings.NewReader(values.Encode()))
	if err != nil {
		return "", errors.New("flash call request failed")
	}
	req.Header.Set("Content-Type", "application/x-www-form-urlencoded")
	client := &http.Client{Timeout: 12 * time.Second, CheckRedirect: func(*http.Request, []*http.Request) error { return http.ErrUseLastResponse }}
	res, err := client.Do(req)
	if err != nil {
		return "", errors.New("flash call unavailable")
	}
	defer res.Body.Close()
	var result struct {
		Status     string
		StatusCode json.RawMessage `json:"status_code"`
		Code       json.RawMessage `json:"code"`
		CallID     string          `json:"call_id"`
	}
	decodeErr := json.NewDecoder(io.LimitReader(res.Body, 8192)).Decode(&result)
	code := providerCode(result.Code)
	if res.StatusCode != http.StatusOK || decodeErr != nil || result.Status != "OK" || !fourPhoneDigits.MatchString(code) {
		statusCode := providerCode(result.StatusCode)
		log.Printf("phone incoming call rejected: http=%d decoded=%t status=%q code=%q valid_otp=%t", res.StatusCode, decodeErr == nil, result.Status, statusCode, fourPhoneDigits.MatchString(code))
		if statusCode != "" {
			return "", &phoneProviderError{Code: statusCode}
		}
		return "", errors.New("flash call rejected")
	}
	// A provider reference helps support trace a call without logging the phone or code.
	if callCheckID.MatchString(result.CallID) && len(result.CallID) <= 40 {
		log.Printf("phone incoming call accepted: provider_ref=%s", result.CallID)
	} else {
		log.Print("phone incoming call accepted")
	}
	return code, nil
}

var fourPhoneDigits = regexp.MustCompile(`^[0-9]{4}$`)
var callCheckID = regexp.MustCompile(`^[0-9]+-[0-9]+$`)
var callPhonePattern = regexp.MustCompile(`^\+[0-9]{8,15}$`)

// Record before sending. A timeout can still mean that the provider charged for delivery.
func (s *service) reservePhoneSMS(accountID, number string, now time.Time) (bool, error) {
	date := now.In(time.FixedZone("MSK", 3*60*60)).Format("2006-01-02")
	file := s.store + ".phone-quota"
	data, err := os.ReadFile(file)
	quota := phoneQuota{}
	if err == nil {
		err = json.Unmarshal(data, &quota)
	}
	if err != nil && !errors.Is(err, os.ErrNotExist) {
		return false, err
	}
	if quota.Date != date {
		quota = phoneQuota{Date: date}
	}
	if quota.Accounts == nil {
		quota.Accounts = map[string]int{}
	}
	if quota.Numbers == nil {
		quota.Numbers = map[string]int{}
	}
	phoneKey := s.hashToken("phone-quota:" + number)
	if quota.Accounts[accountID] >= dailyPhoneLimit || quota.Numbers[phoneKey] >= dailyPhoneLimit || quota.Total >= 100 {
		return false, nil
	}
	quota.Total++
	quota.Accounts[accountID]++
	quota.Numbers[phoneKey]++
	return true, writePrivateJSON(file, quota)
}

// Paid fallback has its own small persisted budget, allowing a retry after free requests.
func (s *service) reservePaidPhoneCall(accountID, number string, now time.Time) (bool, error) {
	date := now.In(time.FixedZone("MSK", 3*60*60)).Format("2006-01-02")
	file := s.store + ".paid-phone-quota"
	data, err := os.ReadFile(file)
	quota := phoneQuota{}
	if err == nil {
		err = json.Unmarshal(data, &quota)
	}
	if err != nil && !errors.Is(err, os.ErrNotExist) {
		return false, err
	}
	if quota.Date != date {
		quota = phoneQuota{Date: date}
	}
	if quota.Accounts == nil {
		quota.Accounts = map[string]int{}
	}
	if quota.Numbers == nil {
		quota.Numbers = map[string]int{}
	}
	key := s.hashToken("paid-phone:" + number)
	if quota.Total >= 10 || quota.Accounts[accountID] >= 2 || quota.Numbers[key] >= 2 {
		return false, nil
	}
	quota.Total++
	quota.Accounts[accountID]++
	quota.Numbers[key]++
	return true, writePrivateJSON(file, quota)
}

func (s *service) reservePaidSMS(accountID, number string, now time.Time) (bool, error) {
	return s.updateSMSQuota(accountID, number, now, false)
}

// Called under s.mu. Only release a reservation on an explicit rejection.
// A timeout could mean the SMS was already billed.
func (s *service) updateSMSQuota(accountID, number string, now time.Time, refund bool) (bool, error) {
	date := now.In(time.FixedZone("MSK", 3*60*60)).Format("2006-01-02")
	file := s.store + ".sms-test-quota"
	data, err := os.ReadFile(file)
	quota := phoneQuota{}
	if err == nil {
		err = json.Unmarshal(data, &quota)
	}
	if err != nil && !errors.Is(err, os.ErrNotExist) {
		return false, err
	}
	if quota.Date != date {
		quota = phoneQuota{Date: date}
	}
	if quota.Accounts == nil {
		quota.Accounts = map[string]int{}
	}
	if quota.Numbers == nil {
		quota.Numbers = map[string]int{}
	}
	key := s.hashToken("paid-sms:" + number)
	if refund {
		if quota.Total < 1 || quota.Accounts[accountID] < 1 || quota.Numbers[key] < 1 {
			return false, nil
		}
		quota.Total--
		quota.Accounts[accountID]--
		quota.Numbers[key]--
		return true, writePrivateJSON(file, quota)
	}
	total, err := strconv.Atoi(env("SMSRU_DAILY_LIMIT", "120"))
	if err != nil || total < 0 {
		return false, errors.New("invalid SMSRU_DAILY_LIMIT")
	}
	perUser, err := strconv.Atoi(env("SMSRU_USER_LIMIT", "4"))
	if err != nil || perUser < 0 {
		return false, errors.New("invalid SMSRU_USER_LIMIT")
	}
	if quota.Total >= min(total, 1000) || quota.Accounts[accountID] >= min(perUser, 10) || quota.Numbers[key] >= min(perUser, 10) {
		return false, nil
	}
	quota.Total++
	quota.Accounts[accountID]++
	quota.Numbers[key]++
	return true, writePrivateJSON(file, quota)
}

func (s *service) phoneOwner(number string) string {
	for _, a := range s.accounts {
		if a.VerifiedPhone == number {
			return a.ID
		}
	}
	return ""
}

// A short-lived proof is generated by the site only after validating the profile session.
func trustedCoachPhoneProof(r *http.Request, identity string) bool {
	secret := env("SVOY_MODERATION_SECRET", "")
	if len(secret) < 32 || identity == "" {
		return false
	}
	stamp := r.Header.Get("X-Svoy-Phone-Time")
	seconds, err := strconv.ParseInt(stamp, 10, 64)
	now := time.Now().Unix()
	if err != nil || seconds < now-60 || seconds > now+5 {
		return false
	}
	proof, err := hex.DecodeString(r.Header.Get("X-Svoy-Phone-Proof"))
	if err != nil {
		return false
	}
	mac := hmac.New(sha256.New, []byte(secret))
	mac.Write([]byte(identity + "\n" + stamp + "\n" + r.Method + "\n" + r.URL.Path))
	return hmac.Equal(proof, mac.Sum(nil))
}

func (s *service) coachPhone(w http.ResponseWriter, r *http.Request) {
	s.mu.Lock()
	defer s.mu.Unlock()
	house := r.Header.Get("X-Aspart-House")
	coach := house == "coach" || house == "coach-new"
	athlete := (house == "1" || house == "athlete-new") && r.Header.Get("X-Svoy-Android-Client") == "athlete"
	if r.Header.Get("X-Svoy-Admin-Surface") == "1" || r.Header.Get("Sec-Fetch-Site") != "" || (!coach && !athlete) {
		reject(w, 403, "", "Откройте профиль в приложении для Android.")
		return
	}
	identity := r.Header.Get("X-Svoy-Approved-Phone-Account")
	active := s.active(r)
	if active != nil && active.ID != identity {
		reject(w, 403, "", "Откройте кабинет своего аккаунта.")
		return
	}
	if active == nil && trustedCoachPhoneProof(r, identity) {
		for i := range s.accounts {
			if s.accounts[i].ID == identity {
				active = &s.accounts[i]
				break
			}
		}
	}
	if active == nil {
		reject(w, 401, "", "Повторно войдите в аккаунт.")
		return
	}
	accountID := active.ID
	if identity != accountID || (!active.EmailVerified && !trustedCoachPhoneProof(r, identity)) {
		reject(w, 403, "", "Подтвердите телефон в своём аккаунте.")
		return
	}
	if r.Method == http.MethodGet {
		respond(w, 200, map[string]any{"enabled": s.smsEnabled(), "phone": active.VerifiedPhone})
		return
	}
	if !s.allowedRequest(r) {
		reject(w, 429, "", "Попробуйте позже.")
		return
	}
	if !s.smsEnabled() {
		reject(w, 503, "", "Подтверждение телефона пока недоступно.")
		return
	}
	var input phoneInput
	if !decode(w, r, &input) {
		return
	}
	now := time.Now()
	for id, item := range s.phoneChallenges {
		if !now.Before(item.Expires) {
			delete(s.phoneChallenges, id)
		}
	}
	switch r.URL.Path {
	case "/api/account/phone/captcha":
		if !validPhoneMethod(w, input) {
			return
		}
		number := normalizePhone(input.Number)
		if number == "" {
			reject(w, 400, "", "Введите российский номер в формате +7.")
			return
		}
		if active.VerifiedPhone == number {
			reject(w, 409, "", "Этот номер уже подтверждён в вашем аккаунте.")
			return
		}
		if !s.allow("phone-captcha:"+accountID, 15*time.Minute, 0, 10, true) || len(s.phoneChallenges) >= 3000 {
			reject(w, 429, "", "Слишком много попыток. Попробуйте позже.")
			return
		}
		id, code := randomHex(16), codeNumber()
		image, err := renderCaptcha(code)
		if err != nil {
			reject(w, 500, "", "Не удалось создать капчу.")
			return
		}
		for previous, pending := range s.phoneChallenges {
			if pending.AccountID == accountID && pending.Stage == "captcha" {
				delete(s.phoneChallenges, previous)
			}
		}
		owner := s.phoneOwner(number)
		transfer := owner != "" && owner != accountID
		if transfer && protected(r) {
			reject(w, 409, "", "Этот номер уже привязан к другому аккаунту.")
			return
		}
		s.phoneChallenges[id] = &phoneChallenge{AccountID: accountID, Number: number, Stage: "captcha",
			Digest: s.hash("phone-captcha:" + id + ":" + code), Expires: now.Add(5 * time.Minute), Transfer: transfer, Paid: input.Paid, SMS: input.SMS || (!input.CallCheck && !input.Paid && env("SMSRU_API_ID", "") != "")}
		respond(w, 201, map[string]any{"challengeId": id, "image": base64.StdEncoding.EncodeToString(image), "transfer": transfer})
	case "/api/account/phone/send", "/api/account/phone/verify":
		item := s.phoneChallenges[input.ID]
		stage := "sms"
		if r.URL.Path == "/api/account/phone/send" {
			stage = "captcha"
		}
		if item == nil || item.Login || item.AccountID != accountID || item.Stage != stage {
			reject(w, 410, "", "Начните подтверждение заново.")
			return
		}
		if stage == "captcha" && (item.Transfer != input.Transfer || (!item.Transfer && s.phoneOwner(item.Number) != "" && s.phoneOwner(item.Number) != accountID)) {
			reject(w, 409, "", "Номер уже связан с аккаунтом. Начните заново и подтвердите перенос.")
			return
		}
		if stage == "sms" && item.CheckID != "" {
			if s.confirmCall(w, input.ID, item, now) {
				s.finishPhone(w, input.ID, item)
			}
			return
		}
		validCode := sixDigits.MatchString(input.Code)
		if stage == "sms" && item.CodeLength == 4 {
			validCode = fourPhoneDigits.MatchString(input.Code)
		}
		if !validCode {
			reject(w, 400, "", "Введите код нужной длины.")
			return
		}
		if !hmac.Equal(item.Digest, s.hash("phone-"+stage+":"+input.ID+":"+input.Code)) {
			item.Attempts++
			if item.Attempts >= 5 {
				delete(s.phoneChallenges, input.ID)
			}
			reject(w, 422, "", "Код не совпал.")
			return
		}
		if stage == "sms" {
			s.finishPhone(w, input.ID, item)
			return
		}
		s.issuePhoneSMS(w, input.ID, item, now, clientKey(r))
	}
}

func validPhoneMethod(w http.ResponseWriter, input phoneInput) bool {
	if (input.Paid && input.SMS) || (input.CallCheck && (input.Paid || input.SMS)) {
		reject(w, 400, "", "Выберите один способ подтверждения.")
		return false
	}
	if (input.CallCheck || input.Paid) && env("SMSRU_API_ID", "") == "" {
		reject(w, 503, "", "Проверка звонком сейчас недоступна.")
		return false
	}
	return true
}

// Both routes require confirmation from the provider. The caller separately
// checks challenge purpose, identity and current phone ownership.
func (s *service) confirmCall(w http.ResponseWriter, id string, item *phoneChallenge, now time.Time) bool {
	if item.Checking || now.Sub(item.LastCheck) < 3*time.Second {
		reject(w, 429, "", "Подождите несколько секунд.")
		return false
	}
	item.LastCheck = now
	// Avoid blocking unrelated sessions while the phone provider responds.
	item.Checking = true
	result, err := func() (callCheckResponse, error) {
		s.mu.Unlock()
		defer s.mu.Lock()
		return smsRUCallCheck("status", url.Values{"check_id": {item.CheckID}})
	}()
	item.Checking = false
	if s.phoneChallenges[id] != item {
		reject(w, 410, "", "Запрос устарел. Начните заново.")
		return false
	}
	if !time.Now().Before(item.Expires) {
		delete(s.phoneChallenges, id)
		reject(w, 410, "", "Время проверки истекло. Начните заново.")
		return false
	}
	if err != nil {
		reject(w, 502, "", "Не удалось проверить звонок.")
		return false
	}
	switch providerCode(result.CheckStatus) {
	case "401":
		return true
	case "400":
		reject(w, 422, "", "Звонок ещё не подтверждён. Позвоните с указанного номера.")
	case "402":
		delete(s.phoneChallenges, id)
		reject(w, 410, "", "Время проверки истекло. Начните заново.")
	default:
		reject(w, 502, "", "Не удалось проверить звонок.")
	}
	return false
}

func (s *service) smsEnabled() bool {
	return s.deliverSMS != nil || env("SMSRU_API_ID", "") != "" || smsAeroConfigured()
}

func (s *service) issuePhoneSMS(w http.ResponseWriter, id string, item *phoneChallenge, now time.Time, ip string) {
	otp := codeNumber()
	// Consume the CAPTCHA before unlocking. A concurrent retry must not pay twice.
	delete(s.phoneChallenges, id)
	var sender string
	if item.SMS {
		if s.deliverSMS == nil && env("SMSRU_API_ID", "") == "" {
			reject(w, 503, "SMS_CONFIG", "Отправка SMS.RU не настроена. Сообщите поддержке.")
			return
		}
		// Both login and profile binding share the same cooldown.
		phoneKey := "sms-destination:" + s.hashToken(item.Number)
		if !s.allow(phoneKey, 10*time.Minute, 30*time.Second, 5, true) {
			w.Header().Set("Retry-After", "30")
			reject(w, 429, "SMS_COOLDOWN", "Подождите перед повторной отправкой SMS.")
			return
		}
	}
	if (item.SMS || item.Paid) && s.deliverSMS == nil {
		var err error
		var balance float64
		var quote smsRUMessageResponse
		func() {
			s.mu.Unlock()
			defer s.mu.Lock()
			if item.SMS {
				sender, err = smsSender()
				if err != nil {
					return
				}
				quote, err = smsRUMessage("cost", item.Number, otp, ip, sender)
				if err != nil {
					return
				}
			}
			balance, err = smsRUBalance()
		}()
		if err != nil {
			reject(w, 502, "", phoneProviderMessage(err, "Сервис недоступен. Выберите «Позвоню сам»."))
			return
		}
		if item.SMS {
			cost := quote.SMS[item.Number]
			if cost.Count != 1 || cost.Cost == nil || *cost.Cost < 0 || *cost.Cost > 25 {
				reject(w, 503, "SMS_COST", "Не удалось подтвердить стоимость SMS. Выберите другой способ.")
				return
			}
			if balance < *cost.Cost {
				reject(w, 503, "SMS_BALANCE", "Недостаточно средств на балансе отправителя SMS.RU.")
				return
			}
		} else if balance < 1 {
			reject(w, 503, "", "Входящие звонки недоступны. Выберите «Позвоню сам».")
			return
		}
	}
	reserve := s.reservePhoneSMS
	if item.Paid {
		reserve = s.reservePaidPhoneCall
	}
	if item.SMS {
		reserve = s.reservePaidSMS
	}
	allowed, err := reserve(item.AccountID, item.Number, now)
	if err != nil {
		reject(w, 503, "", "Не удалось проверить лимит SMS.")
		return
	}
	if !allowed {
		if item.SMS {
			reject(w, 429, "", "Достигнут дневной лимит SMS в приложении. Выберите другой способ подтверждения.")
			return
		}
		if item.Paid {
			reject(w, 429, "", "Входящие звонки на сегодня закончились. Выберите «Позвоню сам» или повторите после 00:00 мск.")
			return
		}
		reject(w, 429, "", "Проверка звонком на сегодня недоступна. Выберите другой способ или повторите после 00:00 мск.")
		return
	}
	method := "sms"
	var check callCheckResponse
	send := s.deliverSMS
	func() {
		s.mu.Unlock()
		defer s.mu.Lock()
		if send == nil && env("SMSRU_API_ID", "") != "" {
			if item.SMS {
				_, err = smsRUMessage("send", item.Number, otp, ip, sender)
				return
			}
			if item.Paid {
				method = "call"
				otp, err = requestFlashCall(item.Number, ip)
				return
			}
			method = "callcheck"
			check, err = smsRUCallCheck("add", url.Values{"phone": {item.Number}, "ip": {ip}})
			if err == nil && (!callCheckID.MatchString(check.CheckID) || !callPhonePattern.MatchString(check.CallPhone)) {
				err = errors.New("invalid call check")
			}
			if !callPhonePattern.MatchString(check.CallPhone2) {
				check.CallPhone2 = ""
			}
			return
		}
		if send == nil {
			send = sendSMSAero
		}
		err = send(item.Number, otp)
	}()
	if err != nil {
		var provider *phoneProviderError
		if item.SMS && errors.As(err, &provider) {
			if _, refundErr := s.updateSMSQuota(item.AccountID, item.Number, now, true); refundErr != nil {
				log.Print("unable to release rejected SMS reservation")
			}
		}
		message := phoneProviderMessage(err, "Не удалось подтвердить отправку кода. Запросите новую капчу через 30 секунд.")
		if item.Paid {
			message = phoneProviderMessage(err, "SMS.RU не подтвердил входящий звонок. Попробуйте позже или выберите бесплатный звонок.")
		}
		reject(w, 502, "", message)
		return
	}
	// Only the latest successfully issued code for this account and number remains usable.
	for oldID, old := range s.phoneChallenges {
		if old.Login == item.Login && old.Stage == "sms" && (old.AccountID == item.AccountID || old.Number == item.Number) {
			delete(s.phoneChallenges, oldID)
		}
	}
	id = randomHex(16)
	expires := time.Now().Add(phoneTTL)
	if method == "callcheck" {
		expires = time.Now().Add(5 * time.Minute)
	}
	s.phoneChallenges[id] = &phoneChallenge{Login: item.Login, Factor: item.Factor, Setup: item.Setup, AccountID: item.AccountID, Number: item.Number, Stage: "sms",
		Digest: s.hash("phone-sms:" + id + ":" + otp), Expires: expires, Transfer: item.Transfer, CodeLength: len(otp), CheckID: check.CheckID}
	response := map[string]any{"challengeId": id, "expiresAt": expires.UnixMilli(), "method": method, "codeLength": len(otp)}
	if method == "callcheck" {
		response["callPhone"] = check.CallPhone
		response["callPhone2"] = check.CallPhone2
		response["codeLength"] = 0
	}
	respond(w, 201, response)
}

func (s *service) finishPhone(w http.ResponseWriter, id string, item *phoneChallenge) {
	if owner := s.phoneOwner(item.Number); owner != "" && owner != item.AccountID && !item.Transfer {
		reject(w, 409, "", "Номер привязан к другому аккаунту. Начните перенос заново.")
		return
	}
	accounts := append([]account(nil), s.accounts...)
	for i := range accounts {
		switch {
		case accounts[i].ID == item.AccountID:
			accounts[i].VerifiedPhone = item.Number
		case accounts[i].VerifiedPhone == item.Number:
			accounts[i].VerifiedPhone = ""
		}
	}
	if err := s.saveAccounts(accounts); err != nil {
		reject(w, 503, "", "Не удалось сохранить номер. Попробуйте ещё раз.")
		return
	}
	delete(s.phoneChallenges, id)
	respond(w, 200, map[string]any{"phone": item.Number})
}
