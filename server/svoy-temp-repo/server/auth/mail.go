package main

import (
	"bytes"
	"crypto/tls"
	_ "embed"
	"encoding/json"
	"errors"
	"fmt"
	"html"
	"io"
	"mime"
	"net"
	"net/http"
	"net/mail"
	"net/smtp"
	"strconv"
	"strings"
	"time"
)

var errMailThrottled = errors.New("mail API rate limited")
var errMailUnconfigured = errors.New("mail is not configured")

func sendMail(recipient, code, surface string) error {
	if key := env("CYXAPUK_MAIL_API_KEY", ""); key != "" {
		return sendCyxapukCode(key, recipient, code, surface)
	}
	return sendSMTPCode(recipient, code, surface)
}

//go:embed confirmation.html
var confirmationHTML string

func confirmationSubject(_ string) string {
	return "Свой темп · Код подтверждения"
}

func confirmationText(code string) string {
	return fmt.Sprintf("Свой темп · Код подтверждения: %s\n\nКод действует 5 минут. Никому его не сообщайте. Если вы его не запрашивали, проигнорируйте это письмо.", code)
}

func sendCyxapukCode(key, recipient, code, surface string) error {
	from, err := mail.ParseAddress(env("CYXAPUK_MAIL_FROM", env("CYXAP_MAIL_FROM", "")))
	if err != nil {
		return errMailUnconfigured
	}
	body, err := json.Marshal(struct {
		To        string `json:"to"`
		From      string `json:"from"`
		Subject   string `json:"subject"`
		Text      string `json:"text"`
		HTML      string `json:"html"`
		ExpiresAt string `json:"expiresAt"`
	}{recipient, from.Address, confirmationSubject(surface), confirmationText(code), strings.ReplaceAll(confirmationHTML, "{{CODE}}", html.EscapeString(code)), time.Now().UTC().Add(5 * time.Minute).Format(time.RFC3339)})
	if err != nil {
		return err
	}
	client := &http.Client{
		Timeout:       5 * time.Second,
		CheckRedirect: func(*http.Request, []*http.Request) error { return http.ErrUseLastResponse },
	}
	idempotencyKey := "login-" + randomHex(16)
	for attempt := 0; attempt < 2; attempt++ {
		request, err := http.NewRequest(http.MethodPost, "https://smtp.id.cyxap.top/api/v1/messages", bytes.NewReader(body))
		if err != nil {
			return err
		}
		request.Header.Set("Authorization", "Bearer "+key)
		request.Header.Set("Content-Type", "application/json")
		request.Header.Set("Idempotency-Key", idempotencyKey)
		response, err := client.Do(request)
		if err != nil {
			if attempt == 0 {
				continue
			}
			return errors.New("mail API connection failed")
		}
		var result struct {
			ID     string `json:"id"`
			Status string `json:"status"`
		}
		decodeErr := json.NewDecoder(io.LimitReader(response.Body, 8192)).Decode(&result)
		response.Body.Close()
		if (response.StatusCode >= 500 || response.StatusCode == http.StatusRequestTimeout) && attempt == 0 {
			continue
		}
		if response.StatusCode != http.StatusAccepted && response.StatusCode != http.StatusOK {
			if response.StatusCode == http.StatusTooManyRequests {
				return errMailThrottled
			}
			return fmt.Errorf("mail API returned HTTP %d", response.StatusCode)
		}
		if decodeErr != nil || result.ID == "" {
			if attempt == 0 {
				continue
			}
			return errors.New("mail API returned no message ID")
		}
		switch result.Status {
		case "queued", "submitted", "deferred", "accepted_by_recipient":
			return nil
		default:
			return errors.New("mail API did not accept the message")
		}
	}
	return errors.New("mail API delivery unconfirmed")
}

func sendSMTPCode(recipient, code, surface string) error {
	host := env("SMTP_HOST", "")
	user := env("SMTP_USER", "")
	password := env("SMTP_PASS", env("SMTP_PASSWORD", ""))
	from, err := mail.ParseAddress(env("MAIL_FROM", user))
	if host == "" || user == "" || password == "" || err != nil {
		return errMailUnconfigured
	}
	port := env("SMTP_PORT", "587")
	portNumber, err := strconv.Atoi(port)
	if err != nil || portNumber < 1 || portNumber > 65535 {
		return errMailUnconfigured
	}
	secure := strings.EqualFold(env("SMTP_SECURE", strconv.FormatBool(port == "465")), "true")
	address := net.JoinHostPort(host, port)
	config := &tls.Config{ServerName: host, MinVersion: tls.VersionTLS12}
	dialer := &net.Dialer{Timeout: 10 * time.Second}
	var conn net.Conn
	if secure {
		conn, err = tls.DialWithDialer(dialer, "tcp", address, config)
	} else {
		conn, err = dialer.Dial("tcp", address)
	}
	if err != nil {
		return err
	}
	defer conn.Close()
	if err = conn.SetDeadline(time.Now().Add(15 * time.Second)); err != nil {
		return err
	}
	client, err := smtp.NewClient(conn, host)
	if err != nil {
		return err
	}
	defer client.Close()
	if !secure {
		if available, _ := client.Extension("STARTTLS"); !available {
			return errors.New("SMTP server does not offer STARTTLS")
		}
		if err = client.StartTLS(config); err != nil {
			return err
		}
	}
	if err = client.Auth(smtp.PlainAuth("", user, password, host)); err != nil {
		return err
	}
	if err = client.Mail(from.Address); err != nil {
		return err
	}
	if err = client.Rcpt(recipient); err != nil {
		return err
	}
	delivery, err := client.Data()
	if err != nil {
		return err
	}
	template := "From: %s\r\nTo: %s\r\nSubject: %s\r\nMIME-Version: 1.0\r\nContent-Type: text/plain; charset=UTF-8\r\nContent-Transfer-Encoding: 8bit\r\n\r\n%s\r\n"
	_, err = fmt.Fprintf(delivery, template, from.String(), recipient,
		mime.QEncoding.Encode("UTF-8", confirmationSubject(surface)),
		strings.ReplaceAll(confirmationText(code), "\n", "\r\n"))

	if closeErr := delivery.Close(); err == nil {
		err = closeErr
	}
	if err != nil {
		return err
	}
	_ = client.Quit()
	return nil
}
