package main

import (
	"context"
	"net/http"
	"slices"
	"strings"
	"time"
)

// Booking details are delivered only to the athlete who owns the booking.
func (a *App) supportTrainingCards(c *Request) []M {
	if c.User["role"] != "athlete" {
		return nil
	}
	var indices []int
	bookings := rows(a.db["bookings"])
	for index, booking := range bookings {
		if booking["athleteId"] == c.User["id"] && booking["status"] == "confirmed" {
			indices = append(indices, index)
		}
	}
	slices.SortStableFunc(indices, func(i, j int) int {
		return bookingTime(bookings[j]["time"]).Compare(bookingTime(bookings[i]["time"]))
	})
	if len(indices) > 20 {
		indices = indices[:20]
	}
	slices.Reverse(indices)
	cards := make([]M, 0, len(indices))
	contacts := make(map[string]string)
	ctx, cancel := context.WithTimeout(c.Context(), 1500*time.Millisecond)
	defer cancel()
	request := *c
	request.Request = c.Request.WithContext(ctx)
	var updated []M
	for _, index := range indices {
		booking := bookings[index]
		coach := a.userByID(str(booking["coachId"]))
		name := first(booking["supportCoachName"], a.chatContact(coach)["fullName"], "Тренер")
		phone := str(booking["supportCoachPhone"])
		identity := str(coach["lineId"])
		if phone == "" && (activeVisit(booking, time.Now()) || truth(booking["checkedAt"]) && !truth(lessonState(booking, nowMS())["finished"])) && identity != "" && !truth(coach["banned"]) && ctx.Err() == nil {
			if _, tried := contacts[identity]; !tried {
				contacts[identity] = a.supportCoachPhone(&request, identity)
			}
			phone = contacts[identity]
		}
		if booking["supportCoachName"] == nil || phone != str(booking["supportCoachPhone"]) {
			if updated == nil {
				updated = slices.Clone(bookings)
			}
			snapshot := copyMap(booking)
			snapshot["supportCoachName"], snapshot["supportCoachPhone"] = name, phone
			updated[index] = snapshot
		}
		card := a.visitCard(booking, activeVisit(booking, time.Now()))
		card["coachName"], card["coachPhone"] = name, phone
		cards = append(cards, card)
	}
	if updated != nil {
		next := copyMap(a.db)
		next["bookings"] = updated
		a.save(next)
	}
	return cards
}

func (a *App) supportCoachPhone(c *Request, identity string) (phone string) {
	if a.httpClient == nil || a.upstream == nil {
		return ""
	}
	defer func() {
		if result := recover(); result != nil {
			if _, expected := result.(apiError); !expected {
				panic(result)
			}
		}
	}()
	client := *a.httpClient
	client.CheckRedirect = func(*http.Request, []*http.Request) error { return http.ErrUseLastResponse }
	number := strings.TrimPrefix(str(a.sendAccountModeration(c, M{"action": "verified-phone", "id": identity}, &client)["phone"]), "+")
	if len(number) != 11 || number[0] != '7' || strings.IndexFunc(number, func(r rune) bool { return r < '0' || r > '9' }) >= 0 {
		return ""
	}
	return "+" + number
}
