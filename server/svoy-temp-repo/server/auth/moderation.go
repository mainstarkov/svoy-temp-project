package main

import (
	"crypto/subtle"
	"maps"
	"net/http"
	"slices"
)

func (s *service) moderationAccount(w http.ResponseWriter, r *http.Request) {
	secret := env("SVOY_MODERATION_SECRET", "")
	if len(secret) < 32 || subtle.ConstantTimeCompare([]byte(r.Header.Get("Authorization")), []byte("Bearer "+secret)) != 1 {
		reject(w, 403, "", "Действие недоступно")
		return
	}
	var input struct {
		Action, ID, Email string
		Profile           profile
		Page              int
		RequireExisting   bool
	}
	if !decode(w, r, &input) {
		return
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	if input.Action == "list" {
		const pageSize = 50
		pages := max(1, (len(s.accounts)+pageSize-1)/pageSize)
		page := max(1, input.Page)
		if page > pages {
			reject(w, 400, "", "Страница не найдена")
			return
		}
		items := make([]map[string]any, 0, pageSize)
		start := (page - 1) * pageSize
		for _, entry := range s.accounts[start:min(start+pageSize, len(s.accounts))] {
			items = append(items, map[string]any{"id": entry.ID, "firstName": entry.FirstName, "lastName": entry.LastName,
				"username": entry.Username, "email": entry.Email, "createdAt": entry.CreatedAt})
		}
		respond(w, 200, map[string]any{"accounts": items, "page": page, "pages": pages})
		return
	}
	if input.Action == "lookup" {
		index := slices.IndexFunc(s.accounts, func(entry account) bool { return entry.ID == input.ID })
		if index < 0 {
			reject(w, 404, "", "Аккаунт не найден")
			return
		}
		entry := s.accounts[index]
		respond(w, 200, map[string]any{"id": entry.ID, "firstName": entry.FirstName, "lastName": entry.LastName, "createdAt": entry.CreatedAt})
		return
	}
	if input.Action == "registration" {
		email := cleanEmail(input.Email)
		identity := input.Profile
		identity.FirstName, identity.LastName = cleanName(identity.FirstName), cleanName(identity.LastName)
		if email == "" || identity.FirstName == "" || identity.LastName == "" || !usernamePattern.MatchString(identity.Username) {
			reject(w, 400, "", "Проверьте почту, имя, фамилию и имя пользователя")
			return
		}
		if s.byEmail(email) != nil || s.usernameTaken(identity.Username) {
			reject(w, 409, "", "Почта или имя пользователя уже используются")
			return
		}
		s.sendCode(w, r, &verification{email: email, intent: "register", profile: identity}, nil, nil)
		return
	}
	index := slices.IndexFunc(s.accounts, func(entry account) bool { return entry.ID == input.ID })
	switch input.Action {
	case "verified-phone":
		if index < 0 {
			reject(w, 404, "", "Аккаунт не найден")
			return
		}
		respond(w, 200, map[string]string{"phone": s.accounts[index].VerifiedPhone})
		return
	case "email":
		if index < 0 {
			reject(w, 404, "", "Аккаунт не найден")
			return
		}
		entry := s.accounts[index]
		address := cleanEmail(input.Email)
		owner := s.byEmail(address)
		if address == "" || !slices.Contains(entry.Emails, address) || owner == nil || owner.ID != entry.ID {
			reject(w, 400, "", "Укажите адрес, который пользователь уже добавил и подтвердил в аккаунте")
			return
		}
		entry.Email, entry.EmailVerified = address, true
		if s.saveAccount(entry) != nil {
			reject(w, 500, "", "Не удалось изменить основную почту")
			return
		}
	case "delete":
		if input.ID == "" {
			reject(w, 400, "", "Укажите аккаунт")
			return
		}
		if index < 0 && input.RequireExisting {
			reject(w, 404, "", "Аккаунт не найден")
			return
		}
		if index >= 0 {
			next := slices.Delete(slices.Clone(s.accounts), index, index+1)
			if s.saveAccounts(next) != nil {
				reject(w, 500, "", "Не удалось удалить аккаунт")
				return
			}
		}
		sessions := maps.Clone(s.sessions)
		for token, session := range sessions {
			if session.AccountID == input.ID {
				delete(sessions, token)
			}
		}
		if err := s.saveSessions(sessions); err != nil {
			reject(w, 500, "", "Не удалось завершить сеансы аккаунта")
			return
		}
		for key, grant := range s.androidGrants {
			if grant.accountID == input.ID {
				delete(s.androidGrants, key)
			}
		}
		for id, item := range s.codes {
			if item.accountID == input.ID {
				delete(s.codes, id)
			}
		}
	default:
		reject(w, 400, "", "Неизвестное действие")
		return
	}
	respond(w, 200, map[string]bool{"ok": true})
}
