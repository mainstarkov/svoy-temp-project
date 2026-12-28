package main

import (
	"cmp"
	"crypto/ecdh"
	"encoding/base64"
	"encoding/json"
	"errors"
	"fmt"
	"log"
	"maps"
	"net/http"
	"net/url"
	"os"
	"reflect"
	"regexp"
	"slices"
	"sort"
	"strconv"
	"strings"
	"sync"
	"time"

	webpush "github.com/SherClockHolmes/webpush-go"
	"golang.org/x/text/collate"
	"golang.org/x/text/language"
)

var chatID = regexp.MustCompile(`(?i)^[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}$`)
var chatClientID = regexp.MustCompile(`^[a-f0-9-]{36}$`)

type pushKeyPair struct {
	Public  string `json:"publicKey"`
	Private string `json:"privateKey"`
}

type ChatState struct {
	sendWindows   map[string]*chatSendWindow
	lastSendSweep time.Time

	eventsMu  sync.Mutex
	listeners map[string]map[chan struct{}]struct{}
	total     int

	vapid     pushKeyPair
	pushSlots chan struct{}
	client    *http.Client
}

func (a *App) reportedConversation(user, peer string) M {
	if peer == "" || peer == user {
		return nil
	}
	for _, conversation := range rows(a.db["conversations"]) {
		athlete, coach := str(conversation["athleteId"]), str(conversation["coachId"])
		if (athlete == user && coach == peer) || (coach == user && athlete == peer) {
			return conversation
		}
	}
	return nil
}

func (a *App) chatWith(user, peer M) M {
	athlete, coach := user, peer
	if str(user["role"]) == "coach" {
		athlete, coach = peer, user
	}
	for _, conversation := range rows(a.db["conversations"]) {
		if str(conversation["athleteId"]) == str(athlete["id"]) && str(conversation["coachId"]) == str(coach["id"]) {
			return conversation
		}
	}
	return nil
}

func (a *App) appendChatMessage(user, peer M, message M) []M {
	athlete, coach := str(user["id"]), str(peer["id"])
	if str(user["role"]) == "coach" {
		athlete, coach = coach, athlete
	}
	conversations := slices.Clone(rows(a.db["conversations"]))
	for i, conversation := range conversations {
		if str(conversation["athleteId"]) == athlete && str(conversation["coachId"]) == coach {
			next := copyMap(conversation)
			next["messages"] = append(slices.Clone(rows(conversation["messages"])), message)
			conversations[i] = next
			return conversations
		}
	}
	return append(conversations, M{"athleteId": athlete, "coachId": coach, "messages": []M{message}})
}

func (a *App) chatPeer(user M, peerID string) M {
	if !chatID.MatchString(peerID) {
		fail(404, "Диалог не найден")
	}
	role := "coach"
	if str(user["role"]) == "coach" {
		role = "athlete"
	}
	peer := a.userByID(peerID)
	if sameProfileAccount(user, peer) {
		fail(403, "Нельзя писать самому себе")
	}
	if peer == nil || str(peer["role"]) != role || !truth(peer["lineId"]) ||
		(role == "coach" && !published(peer) && a.chatWith(user, peer) == nil) {
		fail(404, "Собеседник недоступен")
	}
	return peer
}

func (a *App) chatPhoto(user M) string {
	return str(user["photo"])
}

func sameProfileAccount(user, peer M) bool {
	identity := str(user["lineId"])
	return identity != "" && identity == str(peer["lineId"])
}

func (a *App) chatBlockState(userID, peerID string) (own, other bool) {
	for _, block := range rows(a.db["chatBlocks"]) {
		own = own || (block["userId"] == userID && block["peerId"] == peerID)
		other = other || (block["userId"] == peerID && block["peerId"] == userID)
	}
	return
}

func (a *App) writeChatBlock(c *Request) {
	if !truth(c.User["lineId"]) || c.Header.Get("Origin") != c.Origin {
		fail(403, "Действие недоступно")
	}
	blocked, ok := c.Input["blocked"].(bool)
	if !ok {
		fail(400, "Укажите действие")
	}
	userID := str(c.User["id"])
	peerID := str(a.chatPeer(c.User, str(c.Input["peer"]))["id"])
	blocks := []M{}
	for _, item := range rows(a.db["chatBlocks"]) {
		if item["userId"] != userID || item["peerId"] != peerID {
			blocks = append(blocks, item)
		}
	}
	if blocked {
		blocks = append(blocks, M{"userId": userID, "peerId": peerID})
	}
	next := copyMap(a.db)
	next["chatBlocks"] = blocks
	a.save(next)
	a.signalChat(userID, peerID)
	c.json(M{}, 200)
}

func (a *App) chatContact(peer M) M {
	var lastSeen any
	if truth(peer["lastSeen"]) {
		lastSeen = peer["lastSeen"]
	}
	names := nameFields(peer)
	full := strings.TrimSpace(strings.Join([]string{str(names["lastName"]), str(names["firstName"]), str(names["patronymic"])}, " "))
	return M{"id": peer["id"], "name": peer["name"], "fullName": first(full, peer["name"]), "profileNumber": peer["profileNumber"], "createdAt": peer["createdAt"], "lastSeen": lastSeen, "hasPhoto": a.chatPhoto(peer) != ""}
}

func (a *App) touchPresence(user M) {
	now := nowMS()
	if str(user["role"]) != "coach" || float64(now)-num(user["lastSeen"]) < 50000 {
		return
	}
	users := slices.Clone(rows(a.db["users"]))
	for i, stored := range users {
		if str(stored["id"]) == str(user["id"]) {
			updated := copyMap(stored)
			updated["lastSeen"] = now
			users[i] = updated
			next := copyMap(a.db)
			next["users"] = users
			a.save(next)
			return
		}
	}
}

func (a *App) signalChat(ids ...string) {
	a.chat.eventsMu.Lock()
	defer a.chat.eventsMu.Unlock()
	for _, userID := range ids {
		for listener := range a.chat.listeners[userID] {
			select {
			case listener <- struct{}{}:
			default: // The pending event already tells the client to refresh.
			}
		}
	}
}

func (a *App) chatEvents(c *Request) {
	if !truth(c.User["lineId"]) || incompleteCoach(c.User) || !a.sessionActive(c.Token) {
		fail(401, "Войдите в аккаунт, чтобы открыть сообщения")
	}
	userID := str(c.User["id"])
	listener := make(chan struct{}, 1)
	a.chat.eventsMu.Lock()
	if len(a.chat.listeners[userID]) >= 5 || a.chat.total >= 500 {
		a.chat.eventsMu.Unlock()
		fail(429, "Слишком много подключений")
	}
	if a.chat.listeners == nil {
		a.chat.listeners = make(map[string]map[chan struct{}]struct{})
	}
	if a.chat.listeners[userID] == nil {
		a.chat.listeners[userID] = make(map[chan struct{}]struct{})
	}
	a.chat.listeners[userID][listener] = struct{}{}
	a.chat.total++
	a.chat.eventsMu.Unlock()
	defer func() {
		a.chat.eventsMu.Lock()
		defer a.chat.eventsMu.Unlock()
		delete(a.chat.listeners[userID], listener)
		if len(a.chat.listeners[userID]) == 0 {
			delete(a.chat.listeners, userID)
		}
		a.chat.total--
	}()

	c.W.Header().Set("Content-Type", "text/event-stream; charset=utf-8")
	c.W.Header().Set("Cache-Control", "no-store")
	c.W.Header().Set("X-Accel-Buffering", "no")
	controller := http.NewResponseController(c.W)
	binding, identityID := str(c.Access["accountSessionBinding"]), str(c.Access["lineId"])
	write := func(payload string) bool {
		if !a.sessionActive(c.Token) {
			return false
		}
		// A long-lived stream must not outlive a revoked account session.
		if binding != "" {
			identity, err := a.accountIdentity(c.Context(), c.cookie("line_session"), c.adminSurface(), c.Coach)
			if err != nil {
				return false
			}
			if str(identity["id"]) != identityID {
				a.mu.Lock()
				if str(a.sessions[c.Token]["accountSessionBinding"]) == binding {
					delete(a.sessions, c.Token)
				}
				a.mu.Unlock()
				return false
			}
		}
		_ = controller.SetWriteDeadline(time.Now().Add(5 * time.Second))
		_, err := fmt.Fprint(c.W, payload)
		if err != nil || controller.Flush() != nil {
			return false
		}
		_ = controller.SetWriteDeadline(time.Time{})
		return true
	}
	const update = "event: chat\ndata: {}\n\n"
	if !write(update) {
		return
	}
	heartbeat := time.NewTicker(20 * time.Second)
	defer heartbeat.Stop()
	for {
		select {
		case <-c.Context().Done():
			return
		case <-listener:
			if !write(update) {
				return
			}
		case <-heartbeat.C:
			if !write(": heartbeat\n\n") {
				return
			}
		}
	}
}

func (a *App) pushPublicKey() string {
	if a.chat.vapid.Public != "" {
		return a.chat.vapid.Public
	}
	path := a.stateFile + ".vapid"
	data, err := os.ReadFile(path)
	if errors.Is(err, os.ErrNotExist) {
		private, public, generateErr := webpush.GenerateVAPIDKeys()
		if generateErr != nil {
			panic(generateErr)
		}
		created, _ := json.Marshal(pushKeyPair{Public: public, Private: private})
		file, openErr := os.OpenFile(path, os.O_WRONLY|os.O_CREATE|os.O_EXCL, 0600)
		if openErr == nil {
			_, writeErr := file.Write(created)
			closeErr := file.Close()
			if writeErr != nil || closeErr != nil {
				_ = os.Remove(path)
				panic(errors.Join(writeErr, closeErr))
			}
		} else if !errors.Is(openErr, os.ErrExist) {
			panic(openErr)
		}
		data, err = os.ReadFile(path)
	}
	if err != nil {
		panic(err)
	}
	var pair pushKeyPair
	if err := json.Unmarshal(data, &pair); err != nil {
		panic(fmt.Errorf("load web push keys: %w", err))
	}
	if pair.Public == "" || pair.Private == "" {
		panic("web push key file is missing required fields")
	}
	a.chat.vapid = pair
	return pair.Public
}

func normalizePushSubscription(input M) M {
	endpoint := str(input["endpoint"])
	if endpoint == "" || len(endpoint) > 1500 {
		return nil
	}
	keys := obj(input["keys"])
	key, secret := str(keys["p256dh"]), str(keys["auth"])
	public, err := base64.RawURLEncoding.Strict().DecodeString(key)
	if err != nil || len(public) != 65 || public[0] != 4 {
		return nil
	}
	auth, err := base64.RawURLEncoding.Strict().DecodeString(secret)
	if err != nil || len(auth) != 16 {
		return nil
	}
	if _, err := ecdh.P256().NewPublicKey(public); err != nil {
		return nil
	}
	parsed, err := url.Parse(endpoint)
	if err != nil || parsed.Scheme != "https" || parsed.User != nil || parsed.Host != parsed.Hostname() || parsed.Fragment != "" {
		return nil
	}
	host := strings.ToLower(parsed.Hostname())
	if !slices.Contains([]string{"fcm.googleapis.com", "updates.push.services.mozilla.com", "web.push.apple.com"}, host) &&
		!strings.HasSuffix(host, ".notify.windows.com") && !strings.HasSuffix(host, ".push.apple.com") {
		return nil
	}
	parsed.Host = host
	if parsed.Path == "" {
		parsed.Path = "/"
	}
	return M{"endpoint": parsed.String(), "keys": M{"p256dh": key, "auth": secret}}
}

func matchingPushKeys(left, right M) bool {
	return str(obj(left["keys"])["p256dh"]) == str(obj(right["keys"])["p256dh"]) &&
		str(obj(left["keys"])["auth"]) == str(obj(right["keys"])["auth"])
}

func (a *App) removePushSubscription(userID, endpoint string) {
	if endpoint == "" {
		return
	}
	current := rows(a.db["pushSubscriptions"])
	nextItems := make([]M, 0, len(current))
	for _, item := range current {
		if str(item["userId"]) != userID || str(obj(item["subscription"])["endpoint"]) != endpoint {
			nextItems = append(nextItems, item)
		}
	}
	if len(nextItems) != len(current) {
		next := copyMap(a.db)
		next["pushSubscriptions"] = nextItems
		a.save(next)
	}
}

func (a *App) notifyPush(userID, message, section string) {
	recipient := a.userByID(userID)
	if recipient == nil {
		return
	}
	a.notifyAndroid(userID, section)
	path := workspace(str(recipient["role"]) == "coach") + "#" + section
	payload, _ := json.Marshal(M{"body": message, "path": path})
	for _, item := range rows(a.db["pushSubscriptions"]) {
		if str(item["userId"]) != userID {
			continue
		}
		saved := normalizePushSubscription(obj(item["subscription"]))
		if saved == nil {
			continue
		}
		public := a.pushPublicKey()
		if a.chat.pushSlots == nil {
			a.chat.pushSlots = make(chan struct{}, 64)
			a.chat.client = &http.Client{
				Timeout: 5 * time.Second,
				CheckRedirect: func(_ *http.Request, _ []*http.Request) error {
					return http.ErrUseLastResponse
				},
			}
		}
		options := webpush.Options{
			Subscriber: "https://svtp.duckdns.org", VAPIDPublicKey: public, VAPIDPrivateKey: a.chat.vapid.Private,
			TTL: 86400, HTTPClient: a.chat.client,
		}
		select {
		case a.chat.pushSlots <- struct{}{}:
			go a.sendPush(userID, saved, payload, options, a.chat.pushSlots)
		default:
			log.Print("web push queue is full")
		}
	}
}

func (a *App) sendPush(userID string, saved M, payload []byte, options webpush.Options, slots chan struct{}) {
	defer func() {
		<-slots
		if recover() != nil {
			log.Print("could not update expired web push subscription")
		}
	}()
	keys := obj(saved["keys"])
	endpoint := str(saved["endpoint"])
	subscription := &webpush.Subscription{Endpoint: endpoint, Keys: webpush.Keys{
		P256dh: str(keys["p256dh"]), Auth: str(keys["auth"]),
	}}
	response, err := webpush.SendNotification(payload, subscription, &options)
	if err != nil {
		return
	}
	defer response.Body.Close()
	if response.StatusCode != 404 && response.StatusCode != 410 {
		return
	}
	a.mu.Lock()
	defer a.mu.Unlock()
	for _, item := range rows(a.db["pushSubscriptions"]) {
		current := obj(item["subscription"])
		if str(item["userId"]) == userID && str(current["endpoint"]) == endpoint && matchingPushKeys(current, saved) {
			a.removePushSubscription(userID, endpoint)
			return
		}
	}
}

func chatTextLength(s string) int {
	length := 0
	for _, r := range s {
		length++
		if r > 0xffff {
			length++
		}
	}
	return length
}

func chatRecent(items []M, limit int) []M {
	return items[max(0, len(items)-limit):]
}

func (a *App) personalChatRows(key, userID string) []M {
	result := []M{}
	for _, item := range rows(a.db[key]) {
		if str(item["userId"]) == userID {
			result = append(result, item)
		}
	}
	return result
}

func chatUnread(messages []M, userID string) int {
	unread := 0
	for _, message := range messages {
		if str(message["sender"]) != userID && !truth(message["readAt"]) {
			unread++
		}
	}
	return unread
}

func chatOther(conversation M, userID string) string {
	if str(conversation["athleteId"]) == userID {
		return str(conversation["coachId"])
	}
	if str(conversation["coachId"]) == userID {
		return str(conversation["athleteId"])
	}
	return ""
}

func (a *App) readChatEndpoints(c *Request) bool {
	userID := str(c.User["id"])
	switch c.Path {
	case "/api/chat/attachment":
		a.readAttachment(c)
		return true
	case "/api/athlete/photo":
		if str(c.User["role"]) != "athlete" {
			break
		}
		a.writePrivatePhoto(c, a.chatPhoto(c.User))
		return true
	case "/api/chats", "/api/chat", "/api/chat/photo":
		if !truth(c.User["lineId"]) || incompleteCoach(c.User) {
			fail(401, "Войдите в аккаунт, чтобы открыть сообщения")
		}
		if c.Path != "/api/chats" {
			peer := a.chatPeer(c.User, c.URL.Query().Get("peer"))
			conversation := a.chatWith(c.User, peer)
			if c.Coach && conversation == nil {
				fail(404, "Диалог ещё не начат")
			}
			if c.Path == "/api/chat/photo" {
				a.writePrivatePhoto(c, a.chatPhoto(peer))
			} else {
				messages := rows(conversation["messages"])
				if messages == nil {
					messages = []M{}
				}
				own, other := a.chatBlockState(userID, str(peer["id"]))
				contact := a.chatContact(peer)
				if c.User["role"] == "coach" && peer["role"] == "athlete" && conversation != nil && !own && !other {
					contact["goal"], contact["preparation"] = peer["goal"], peer["preparation"]
				}
				c.json(M{"peer": contact, "visits": a.visits(c.User, peer), "messages": messages, "blockedByYou": own, "canSend": !own && !other, "canReport": conversation != nil}, 200)
			}
			return true
		}
		result := []M{}
		for _, conversation := range rows(a.db["conversations"]) {
			peer := a.userByID(chatOther(conversation, userID))
			messages := rows(conversation["messages"])
			if peer != nil && !sameProfileAccount(c.User, peer) && len(messages) > 0 {
				result = append(result, M{"peer": a.chatContact(peer), "last": messages[len(messages)-1], "unread": chatUnread(messages, userID)})
			}
		}
		sort.SliceStable(result, func(i, j int) bool {
			return num(obj(result[i]["last"])["time"]) > num(obj(result[j]["last"])["time"])
		})
		c.json(result, 200)
		return true
	case "/api/support", "/api/notifications":
		if !truth(c.User["lineId"]) {
			fail(401, "Сначала войдите в аккаунт")
		}
		notices := chatRecent(a.personalChatRows("notifications", userID), 50)
		tickets := a.personalChatRows("supportTickets", userID)
		if c.Path == "/api/notifications" {
			unread := 0
			for _, conversation := range rows(a.db["conversations"]) {
				if chatOther(conversation, userID) != "" {
					unread += chatUnread(rows(conversation["messages"]), userID)
				}
			}
			tickets = chatRecent(tickets, 30)
			slices.Reverse(notices)
			slices.Reverse(tickets)
			c.json(M{"messages": notices, "support": tickets, "unreadChats": unread}, 200)
			return true
		}
		messages := []M{}
		for _, ticket := range chatRecent(tickets, 50) {
			message := M{"id": ticket["id"], "photoId": ticket["photoId"], "file": ticket["file"], "sender": userID, "text": ticket["text"], "time": ticket["time"]}
			if target := first(ticket["subjectId"], ticket["peerId"]); target != nil {
				message["subjectId"] = target
				message["subjectNumber"] = a.userByID(str(target))["profileNumber"]
			}
			messages = append(messages, message)
			if truth(ticket["answer"]) {
				answeredAt, order := ticket["answeredAt"], ticket["answeredAt"]
				if !truth(answeredAt) {
					answeredAt, order = nil, ticket["time"]
				}
				messages = append(messages, M{"id": str(ticket["id"]) + "-reply", "sender": "support", "text": ticket["answer"], "time": answeredAt, "order": order})
			}
		}
		unread := []any{}
		for _, notice := range notices {
			if !truth(notice["read"]) {
				unread = append(unread, notice["id"])
			}
			text := str(notice["text"])
			if text != "У вас новый ответ в чате поддержки." && !strings.HasPrefix(text, "Ответ администратора: ") {
				messages = append(messages, M{"id": notice["id"], "sender": "support", "text": text, "time": notice["time"], "notice": true})
			}
		}
		order := func(item M) float64 {
			if truth(item["order"]) {
				return num(item["order"])
			}
			return num(item["time"])
		}
		sort.SliceStable(messages, func(i, j int) bool { return order(messages[i]) < order(messages[j]) })
		chats := []M{}
		for _, conversation := range rows(a.db["conversations"]) {
			if peer := a.userByID(chatOther(conversation, userID)); peer != nil {
				chats = append(chats, M{"id": peer["id"], "name": peer["name"]})
			}
		}
		russian := collate.New(language.Russian)
		sort.SliceStable(chats, func(i, j int) bool { return russian.CompareString(str(chats[i]["name"]), str(chats[j]["name"])) < 0 })
		c.W.Header().Set("Cache-Control", "no-store")
		c.json(M{"messages": messages, "chats": chats, "unreadNoticeIds": unread, "visits": a.supportTrainingCards(c)}, 200)
		return true
	case "/api/moderation", "/api/moderation/conversation":
		a.readModeration(c)
		return true
	}
	return false
}

func (a *App) supportHistory(userID string, tickets []M) []M {
	messages := []M{}
	for _, ticket := range chatRecent(tickets, 50) {
		message := M{"id": ticket["id"], "photoId": ticket["photoId"], "file": ticket["file"], "sender": userID, "text": ticket["text"], "time": ticket["time"]}
		if target := first(ticket["subjectId"], ticket["peerId"]); target != nil {
			message["subjectId"] = target
			message["subjectNumber"] = a.userByID(str(target))["profileNumber"]
		}
		if truth(ticket["text"]) {
			messages = append(messages, message)
		}
		if truth(ticket["answer"]) {
			answeredAt, order := ticket["answeredAt"], ticket["answeredAt"]
			if !truth(answeredAt) {
				answeredAt, order = nil, ticket["time"]
			}
			messages = append(messages, M{"id": str(ticket["id"]) + "-reply", "sender": "support", "text": ticket["answer"], "time": answeredAt, "order": order})
		}
	}
	return messages
}

func (a *App) readModeration(c *Request) {
	if !c.Admin {
		fail(403, "Раздел доступен администраторам")
	}
	if c.Path == "/api/moderation" {
		switch c.URL.Query().Get("view") {
		case "user":
			a.adminUserDetails(c)
			return
		case "reviews":
			a.readModerationReviews(c)
			return
		case "support":
			a.readSupportInbox(c)
			return
		}
	}
	if c.URL.Query().Get("view") == "users" && c.Path == "/api/moderation" {
		a.readModerationUsers(c)
		return
	}

	if c.Path == "/api/moderation/conversation" {
		if userID := c.URL.Query().Get("supportUser"); userID != "" {
			user := a.userByID(userID)
			tickets := a.personalChatRows("supportTickets", userID)
			if user == nil || len(tickets) == 0 {
				fail(404, "Чат поддержки не найден")
			}
			messages := a.supportHistory(userID, tickets)
			slices.SortStableFunc(messages, func(left, right M) int {
				return cmp.Compare(num(first(left["order"], left["time"])), num(first(right["order"], right["time"])))
			})
			var selected M
			for _, ticket := range tickets {
				if str(ticket["id"]) == c.URL.Query().Get("report") {
					selected = copyMap(ticket)
					selected["subjectNumber"] = a.userByID(str(first(ticket["subjectId"], ticket["peerId"])))["profileNumber"]
					break
				}
			}
			for _, message := range messages {
				if message["sender"] == userID {
					message["hasPhoto"] = truth(user["photo"])
				}
			}
			c.W.Header().Set("Cache-Control", "no-store")
			c.json(M{"messages": messages, "name": user["name"], "profileNumber": user["profileNumber"], "report": selected, "trainingVisits": a.adminTrainingVisits(userID, "")}, 200)
			return
		}

		peerID := c.URL.Query().Get("peer")
		if peerID != "" {
			athleteID := c.URL.Query().Get("athlete")
			peer := a.userByID(peerID)
			var conversation M
			for _, item := range rows(a.db["conversations"]) {
				if item["coachId"] == peerID && item["athleteId"] == athleteID {
					conversation = item
					break
				}
			}
			if peer == nil || conversation == nil {
				fail(404, "Диалог не найден")
			}
			messages := []M{}
			for _, item := range rows(conversation["messages"]) {
				name := "Поддержка"
				if str(item["sender"]) != "admin" && !truth(item["admin"]) {
					if sender := a.userByID(str(item["sender"])); sender != nil {
						name = str(sender["name"])
					}
				}
				messages = append(messages, M{"id": item["id"], "photoId": item["photoId"], "file": item["file"], "location": item["location"], "text": item["text"], "time": item["time"], "name": name, "sender": item["sender"], "admin": item["admin"], "hasPhoto": truth(a.userByID(str(item["sender"]))["photo"])})
			}
			c.W.Header().Set("Cache-Control", "no-store")
			c.json(M{"messages": messages, "peer": M{"id": peerID, "name": peer["name"]}, "trainingVisits": a.adminTrainingVisits(athleteID, peerID), "athleteName": a.userByID(athleteID)["name"], "bookings": a.adminChatBookings(athleteID, peerID), "canReply": str(c.Access["lineId"]) == "" || (str(peer["lineId"]) != str(c.Access["lineId"]) && str(a.userByID(athleteID)["lineId"]) != str(c.Access["lineId"]))}, 200)
			return
		}
		ticketID := c.URL.Query().Get("ticket")
		var conversation M
		for _, ticket := range rows(a.db["supportTickets"]) {
			if str(ticket["id"]) == ticketID && !truth(ticket["closed"]) {
				conversation = a.reportedConversation(str(ticket["userId"]), str(ticket["peerId"]))
				break
			}
		}
		if conversation == nil {
			fail(404, "К обращению не привязан открытый для проверки диалог")
		}
		messages := []M{}
		for _, item := range rows(conversation["messages"]) {
			name := str(a.userByID(str(item["sender"]))["name"])
			if name == "" {
				name = "Участник"
			}
			messages = append(messages, M{"text": item["text"], "time": item["time"], "name": name})
		}
		c.json(M{"messages": messages}, 200)
		return
	}
	queue := []M{}
	queueTotal := 0
	queueLimit := -1 // Existing clients retain their original response unless they opt in.
	if raw := c.URL.Query().Get("queueLimit"); raw != "" {
		limit, err := strconv.Atoi(raw)
		if err != nil || limit < 0 || limit > 10 {
			fail(400, "Некорректный лимит очереди")
			return
		}
		queueLimit = limit
	}
	for _, user := range rows(a.db["users"]) {
		review := reviewOf(user)
		if truth(user["lineId"]) && truth(user["coach"]) && str(review["status"]) == "pending" {
			queueTotal++
			if queueLimit < 0 || len(queue) < queueLimit {
				queue = append(queue, M{"profile": coachCard(user), "review": review, "profileNumber": user["profileNumber"], "banned": truth(user["banned"])})
			}
		}
	}
	tickets := []M{}
	for _, ticket := range rows(a.db["supportTickets"]) {
		if !truth(ticket["closed"]) {
			item := copyMap(ticket)
			item["name"] = str(a.userByID(str(item["userId"]))["name"])
			item["subjectNumber"] = a.userByID(str(first(item["subjectId"], item["peerId"])))["profileNumber"]
			tickets = append(tickets, item)
		}
	}
	dialogs := []M{}
	for _, conversation := range rows(a.db["conversations"]) {
		athlete, coach := a.userByID(str(conversation["athleteId"])), a.userByID(str(conversation["coachId"]))
		if athlete == nil || coach == nil {
			continue
		}
		messages := rows(conversation["messages"])
		if len(messages) == 0 {
			continue
		}
		last := messages[len(messages)-1]
		adminID := str(c.Access["lineId"])
		canReply := adminID == "" || (str(athlete["lineId"]) != adminID && str(coach["lineId"]) != adminID)
		dialogs = append(dialogs, M{"canReply": canReply, "athleteId": athlete["id"], "athleteName": athlete["name"], "coachId": coach["id"], "coachName": coach["name"], "athleteHasPhoto": truth(athlete["photo"]), "coachHasPhoto": truth(coach["photo"]), "lastSender": last["sender"], "last": last["text"], "time": last["time"]})
	}
	sort.SliceStable(dialogs, func(i, j int) bool { return num(dialogs[i]["time"]) > num(dialogs[j]["time"]) })
	c.json(M{"queue": queue, "queueTotal": queueTotal, "tickets": tickets, "dialogs": dialogs}, 200)
}

// Reviews are fetched page by page, so the browser never receives the full queue.
func (a *App) readModerationReviews(c *Request) {
	const pageSize = 10
	count := 0
	for _, user := range rows(a.db["users"]) {
		if truth(user["lineId"]) && truth(user["coach"]) && str(reviewOf(user)["status"]) == "pending" {
			count++
		}
	}
	pages := max(1, (count+pageSize-1)/pageSize)
	page, _ := strconv.Atoi(c.URL.Query().Get("page"))
	page = max(1, min(page, pages))
	start, seen := (page-1)*pageSize, 0
	queue := []M{}
	for _, user := range rows(a.db["users"]) {
		review := reviewOf(user)
		if !truth(user["lineId"]) || !truth(user["coach"]) || str(review["status"]) != "pending" {
			continue
		}
		if seen >= start && len(queue) < pageSize {
			queue = append(queue, M{"profile": coachCard(user), "review": review, "profileNumber": user["profileNumber"], "banned": truth(user["banned"])})
		}
		seen++
		if len(queue) == pageSize {
			break
		}
	}
	c.W.Header().Set("Cache-Control", "no-store")
	c.json(M{"queue": queue, "page": page, "pages": pages, "total": count}, 200)
}

func (a *App) readSupportInbox(c *Request) {
	inbox := map[string]M{}
	reports := []M{}
	for _, ticket := range rows(a.db["supportTickets"]) {
		userID := str(ticket["userId"])
		user := a.userByID(userID)
		if user == nil {
			continue
		}
		name := user["name"]
		isReport := truth(first(ticket["subjectId"], ticket["peerId"]))
		if isReport && !truth(ticket["closed"]) {
			reports = append(reports, M{"id": ticket["id"], "userId": userID, "name": name, "hasPhoto": truth(user["photo"]), "text": ticket["text"], "time": ticket["time"]})
		}
		item := inbox[userID]
		if item == nil {
			item = M{"userId": userID, "name": name, "hasPhoto": truth(user["photo"]), "pending": 0, "pendingTimes": []int64{}}
			inbox[userID] = item
		}
		if !isReport && !truth(ticket["closed"]) {
			item["pending"] = item["pending"].(int) + 1
			item["pendingTimes"] = append(item["pendingTimes"].([]int64), int64(num(ticket["time"])))
			if num(ticket["time"]) > num(item["lastPendingAt"]) {
				item["lastPendingAt"] = ticket["time"]
			}
		}
		lastTime, last := ticket["time"], ticket["text"]
		if truth(ticket["answer"]) && num(ticket["answeredAt"]) >= num(lastTime) {
			lastTime, last = ticket["answeredAt"], ticket["answer"]
		}
		if num(lastTime) >= num(item["time"]) {
			item["time"], item["text"] = lastTime, last
		}
	}
	threads := slices.Collect(maps.Values(inbox))
	order := func(left, right M) int {
		if n := cmp.Compare(num(right["time"]), num(left["time"])); n != 0 {
			return n
		}
		return cmp.Compare(str(left["userId"]), str(right["userId"]))
	}
	slices.SortFunc(threads, order)
	slices.SortStableFunc(reports, order)
	c.json(M{"threads": threads, "reports": reports}, 200)
}

func (a *App) readModerationUsers(c *Request) {
	query := c.URL.Query()
	needle := normalizeAdminSearch(query.Get("q"))
	words := strings.Fields(needle)
	users := []M{}
	pendingCount := 0
	for _, user := range rows(a.db["users"]) {
		if !truth(user["lineId"]) {
			continue
		}
		if role := query.Get("role"); role != "" && role != str(user["role"]) {
			continue
		}
		number := int64(num(user["profileNumber"]))
		if number <= 0 {
			continue
		}
		names := nameFields(user)
		name := normalizeAdminSearch(strings.Join([]string{str(user["name"]), str(names["name"]), str(names["firstName"]), str(names["lastName"]), str(names["patronymic"])}, " "))
		numberQuery := strings.TrimPrefix(needle, "#")
		if n, err := strconv.ParseInt(numberQuery, 10, 64); err == nil {
			if n != number {
				continue
			}
		} else if slices.ContainsFunc(words, func(word string) bool { return !strings.Contains(name, word) }) {
			continue
		}
		if truth(user["coach"]) && str(reviewOf(user)["status"]) == "pending" {
			pendingCount++
		} else if query.Get("status") == "pending" {
			continue
		}
		users = append(users, user)
	}
	sort.SliceStable(users, func(i, j int) bool {
		left, right := num(users[i]["profileNumber"]), num(users[j]["profileNumber"])
		if query.Get("order") == "desc" {
			return left > right
		}
		return left < right
	})
	const pageSize = 10
	pages := max(1, (len(users)+pageSize-1)/pageSize)
	page, _ := strconv.Atoi(query.Get("page"))
	page = max(1, min(page, pages))
	start := (page - 1) * pageSize
	items := []M{}
	for _, user := range users[start:min(start+pageSize, len(users))] {
		item := adminUserCard(user)
		items = append(items, item)
	}
	c.json(M{"users": items, "page": page, "pages": pages, "total": len(users), "pendingCount": pendingCount, "start": start}, 200)
}

func adminUserCard(user M) M {
	item := M{"id": user["id"], "profileNumber": user["profileNumber"], "name": user["name"], "role": user["role"], "banned": truth(user["banned"]), "goal": user["goal"], "preparation": user["preparation"], "metro": user["preferredMetro"], "hasPhoto": truth(user["photo"])}
	names := nameFields(user)
	for _, field := range []string{"firstName", "lastName", "patronymic"} {
		item[field] = names[field]
	}
	item["birthDate"] = user["birthDate"]
	if truth(user["coach"]) {
		item["profile"], item["review"] = coachCard(user), reviewOf(user)
	}
	return item
}

func normalizeAdminSearch(input string) string {
	return strings.ReplaceAll(strings.ToLower(strings.TrimSpace(input)), "ё", "е")
}

func chatNotice(userID, message string) M {
	return M{"id": id(), "userId": userID, "text": message, "time": nowMS()}
}

func appendChatNotice(next M, userID, message string) {
	next["notifications"] = append(slices.Clone(rows(next["notifications"])), chatNotice(userID, message))
}

func (a *App) accountBanned(identity string) bool {
	for _, profile := range a.profiles(identity) {
		if truth(profile["banned"]) {
			return true
		}
	}
	return false
}

func (a *App) moderateAccount(c *Request) {
	target := a.userByID(str(c.Input["id"]))
	identity := str(target["lineId"])
	banned, ok := c.Input["banned"].(bool)
	if identity == "" || !ok {
		fail(400, "Проверьте пользователя и действие")
	}
	if identity == str(c.Access["lineId"]) || a.admins[identity] {
		fail(403, "Нельзя заблокировать администратора")
	}
	for _, profile := range a.profiles(identity) {
		if a.admins[str(profile["id"])] {
			fail(403, "Нельзя заблокировать администратора")
		}
	}
	users := slices.Clone(rows(a.db["users"]))
	for i, profile := range users {
		if str(profile["lineId"]) == identity {
			users[i] = copyMap(profile)
			users[i]["banned"] = banned
		}
	}
	next := copyMap(a.db)
	next["users"] = users
	a.save(next)
	c.json(M{}, 200)
}

func (a *App) editModeratedProfile(c *Request) {
	target := a.userByID(str(c.Input["id"]))
	identity := str(target["lineId"])
	if identity == "" {
		fail(404, "Профиль не найден")
	}
	if a.admins[identity] || slices.ContainsFunc(a.profiles(identity), func(profile M) bool {
		return a.admins[str(profile["id"])]
	}) {
		fail(403, "Этот профиль нельзя редактировать через модерацию")
	}
	firstName, lastName, patronymic := trim(c.Input["firstName"]), trim(c.Input["lastName"]), trim(c.Input["patronymic"])
	if firstName == "" || lastName == "" || utfLen(firstName) > 60 || utfLen(lastName) > 60 || utfLen(patronymic) > 60 {
		fail(400, "Проверьте фамилию, имя и отчество")
	}
	updated := copyMap(target)
	fields := updated
	if coach := obj(updated["coach"]); coach != nil {
		fields = copyMap(coach)
		updated["coach"] = fields
	}
	fields["firstName"], fields["lastName"], fields["patronymic"] = firstName, lastName, patronymic
	updated["name"] = fullName(firstName, patronymic, lastName)
	fields["name"] = updated["name"]
	setProfileYear(updated, c.Input)
	if date := trim(c.Input["birthDate"]); date != "" && str(target["role"]) == "athlete" {
		parsed, err := time.Parse(time.DateOnly, date)
		if err != nil || parsed.Year() < 1900 || date > time.Now().In(moscow).Format(time.DateOnly) {
			fail(400, "Проверьте дату рождения")
		}
		if year, supplied := c.Input["birthYear"]; supplied && int(num(year)) != parsed.Year() {
			fail(400, "Год рождения не совпадает с датой")
		}
		updated["birthDate"] = date
		updated["birthYear"] = parsed.Year()
	}
	// Optional fields are validated before any data is committed.
	textFields := map[string]int{"goal": 240, "preparation": 400}
	if str(target["role"]) == "athlete" {
		for key, limit := range textFields {
			if raw, supplied := c.Input[key]; supplied {
				value, ok := raw.(string)
				if !ok || utfLen(strings.TrimSpace(value)) > limit {
					fail(400, "Проверьте данные спортсмена")
				}
				updated[key] = strings.TrimSpace(value)
			}
		}
	}
	if str(target["role"]) == "coach" && obj(updated["coach"]) != nil {
		if _, placeSupplied := c.Input["place"]; placeSupplied {
			place := trim(c.Input["place"])
			line := trim(c.Input["stationLine"])
			point := a.locations[place]
			if line != "" {
				point = nil
				for _, station := range a.metroData {
					if len(station) >= 4 && str(station[0]) == place && str(station[3]) == line {
						point = []float64{num(station[1]), num(station[2])}
						break
					}
				}
			}
			if place == "" || point == nil {
				fail(400, "Выберите станцию и линию из справочника метро")
			}
			stops := a.metroStops(c.Input, obj(target["coach"]), "place", place, line)
			if place != str(fields["place"]) || line != str(fields["stationLine"]) {
				delete(fields, "trainingPoint")
			}
			fields["place"], fields["stationLine"], fields["point"], fields["metroStops"] = place, line, point, stops
		} else if _, lineSupplied := c.Input["stationLine"]; lineSupplied {
			fail(400, "Укажите станцию вместе с линией")
		}
		if value, supplied := c.Input["travel"]; supplied {
			if !integer(value) || num(value) < 0 || num(value) > 25 {
				fail(400, "Проверьте радиус выезда")
			}
			fields["travel"] = value
		}
		for key, limit := range map[string]int{"sport": 40, "specialty": 80, "skills": 600, "workHistory": 600, "certificates": 400} {
			if raw, supplied := c.Input[key]; supplied {
				value, ok := raw.(string)
				value = strings.TrimSpace(value)
				if !ok || utfLen(value) > limit || (key == "sport" && !validSportName(value)) {
					fail(400, "Проверьте данные тренера")
				}
				fields[key] = value
			}
		}
		for key, limit := range map[string]float64{"years": 80, "price": 100000} {
			if value, supplied := c.Input[key]; supplied {
				if !integer(value) || num(value) < 0 || num(value) > limit {
					fail(400, "Проверьте стаж и стоимость")
				}
				fields[key] = value
				if key == "price" {
					delete(fields, "negotiable")
				}
			}
		}
	}
	if review := obj(target["review"]); review != nil && str(target["role"]) == "coach" &&
		(!reflect.DeepEqual(updated["coach"], target["coach"]) || !reflect.DeepEqual(updated["birthYear"], target["birthYear"])) {
		revised := copyMap(review)
		revised["version"] = num(review["version"]) + 1
		updated["review"] = revised
	}
	a.replaceUser(updated)
	c.json(M{}, 200)
}

func (a *App) writeModeration(c *Request) {
	if !c.Admin || c.Header.Get("Origin") != c.Origin {
		fail(403, "Раздел доступен администраторам")
	}
	switch c.Path {
	case "/api/moderation/profile":
		a.moderateProfile(c)
		return
	case "/api/moderation/booking":
		a.moderateBooking(c)
		return
	}
	if c.Path == "/api/moderation/manage-account" {
		a.manageAccount(c)
		return
	}
	if c.Path == "/api/moderation/profile-details" {
		a.editModeratedProfile(c)
		return
	}
	if c.Path == "/api/moderation/profile-media" {
		a.editModeratedProfileMedia(c)
		return
	}
	if c.Path == "/api/moderation/account" {
		a.moderateAccount(c)
		return
	}
	if c.Path == "/api/moderation/chat/send" {
		a.writeModerationChat(c)
		return
	}
	text := checkedMessageText(c.Input)
	if chatTextLength(text) > 1500 {
		fail(400, "Комментарий должен быть до 1500 символов")
	}
	next := copyMap(a.db)
	if c.Path == "/api/moderation/review" {
		target := str(c.Input["id"])
		coach := a.userByID(target)
		if !truth(coach["coach"]) || !truth(coach["lineId"]) {
			fail(404, "Анкета не найдена")
		}
		prior := reviewOf(coach)
		decision := str(c.Input["decision"])
		if (str(prior["status"]) != "pending" && !(str(prior["status"]) == "approved" && decision == "changes")) || c.Input["version"] == nil || num(prior["version"]) != num(c.Input["version"]) {
			fail(409, "Анкета обновилась. Откройте её заново.")
		}
		if (decision != "approved" && decision != "changes") || (decision == "changes" && text == "") {
			fail(400, "Укажите, что нужно исправить")
		}
		if decision == "approved" && len(coachCertificatePhotos(coach)) > 0 && c.Input["documentsChecked"] != true {
			fail(400, "Откройте документы и подтвердите их проверку")
		}
		if decision == "approved" {
			a.requireCoachPhone(coach, c)
		}
		updated := copyMap(coach)
		updated["review"] = M{"status": decision, "version": prior["version"], "text": text, "time": nowMS()}
		users := slices.Clone(rows(a.db["users"]))
		for i, user := range users {
			if str(user["id"]) == target {
				users[i] = updated
				break
			}
		}
		next["users"] = users
		message := "Анкета одобрена и опубликована."
		if decision == "changes" {
			message = "Анкета возвращена на исправление. " + text
		}
		appendChatNotice(next, target, message)
		a.save(next)
		a.signalChat(target)
		a.notifyPush(target, "Обновился статус вашей анкеты.", "chat/support")
	} else {
		target := str(c.Input["id"])
		tickets := slices.Clone(rows(a.db["supportTickets"]))
		if text == "" {
			fail(400, "Напишите ответ")
		}
		userID := str(c.Input["supportUser"])
		now := nowMS()
		if target != "" {
			index := slices.IndexFunc(tickets, func(item M) bool {
				return str(item["id"]) == target && !truth(item["closed"]) && (userID == "" || str(item["userId"]) == userID)
			})
			if index < 0 {
				fail(404, "Обращение уже закрыто или не найдено")
			}
			ticket := copyMap(tickets[index])
			ticket["answer"], ticket["answeredAt"], ticket["closed"] = text, now, true
			tickets[index] = ticket
			userID = str(ticket["userId"])
		} else {
			if a.userByID(userID) == nil || len(a.personalChatRows("supportTickets", userID)) == 0 {
				fail(404, "Чат поддержки не найден")
			}
			for i, ticket := range tickets {
				if str(ticket["userId"]) == userID && !truth(ticket["closed"]) && !truth(first(ticket["subjectId"], ticket["peerId"])) {
					closed := copyMap(ticket)
					closed["closed"] = true
					tickets[i] = closed
				}
			}
			tickets = append(tickets, M{"id": id(), "userId": userID, "answer": text, "answeredAt": now, "time": now, "closed": true})
		}
		next["supportTickets"] = tickets
		appendChatNotice(next, userID, "У вас новый ответ в чате поддержки.")
		a.save(next)
		a.signalChat(userID)
		a.notifyPush(userID, "Поддержка ответила на ваше сообщение.", "chat/support")
	}
	c.json(M{}, 200)
}

func (a *App) writeModerationChat(c *Request) {
	athleteID := str(c.Input["athlete"])
	peerID, text := str(c.Input["peer"]), checkedMessageText(c.Input)
	if !chatID.MatchString(athleteID) || !chatID.MatchString(peerID) || chatTextLength(text) == 0 || chatTextLength(text) > 1500 {
		fail(400, "Проверьте диалог и текст сообщения")
	}
	peer := a.userByID(peerID)
	if peer == nil {
		fail(404, "Диалог не найден")
	}
	var conversation M
	conversationIndex := -1
	for i, item := range rows(a.db["conversations"]) {
		if item["coachId"] == peerID && item["athleteId"] == athleteID {
			conversation = item
			conversationIndex = i
			break
		}
	}
	if conversation == nil {
		fail(404, "Диалог не найден")
	}
	if adminID := str(c.Access["lineId"]); adminID != "" &&
		(str(peer["lineId"]) == adminID || str(a.userByID(athleteID)["lineId"]) == adminID) {
		fail(403, "В собственном диалоге отвечайте из обычного кабинета")
	}
	messageID := str(c.Input["id"])
	if chatClientID.MatchString(messageID) {
		for _, prior := range rows(conversation["messages"]) {
			if prior["sender"] == "admin" && prior["id"] == messageID {
				c.json(M{"message": prior}, 200)
				return
			}
		}
	} else {
		messageID = id()
	}
	message := M{"id": messageID, "sender": "admin", "senderName": "Поддержка", "admin": true, "text": text, "time": nowMS()}
	next := copyMap(a.db)
	conversations := slices.Clone(rows(a.db["conversations"]))
	updated := copyMap(conversation)
	updated["messages"] = append(slices.Clone(rows(conversation["messages"])), message)
	conversations[conversationIndex] = updated
	next["conversations"] = conversations
	a.saveChatItem(next, c, message)
	if str(conversation["athleteId"]) != "" {
		a.signalChat(str(conversation["athleteId"]))
		a.notifyPush(str(conversation["athleteId"]), "Новое сообщение от поддержки.", "chats")
	}
	if str(conversation["coachId"]) != "" {
		a.signalChat(str(conversation["coachId"]))
		a.notifyPush(str(conversation["coachId"]), "Новое сообщение от поддержки.", "chats")
	}
	c.json(M{"message": message}, 201)
}

func (a *App) chatPushSetup(c *Request) {
	userID := str(c.User["id"])
	if !truth(c.User["lineId"]) || c.Header.Get("Origin") != c.Origin {
		fail(403, "Войдите в аккаунт на сайте")
	}
	if c.Path == "/api/push/unsubscribe" {
		a.removePushSubscription(userID, str(c.Input["endpoint"]))
		c.json(M{}, 200)
		return
	}
	subscription := normalizePushSubscription(obj(c.Input["subscription"]))
	if subscription == nil {
		fail(400, "Этот браузер не смог настроить уведомления")
	}
	endpoint := str(subscription["endpoint"])
	current := rows(a.db["pushSubscriptions"])
	items := make([]M, 0, len(current)+1)
	count := 0
	for _, item := range current {
		owner := str(item["userId"])
		prior := obj(item["subscription"])
		if str(prior["endpoint"]) == endpoint {
			same := matchingPushKeys(prior, subscription)
			if owner != userID && !same {
				fail(409, "Создайте новую подписку в браузере")
			}
			if owner == userID && same {
				c.json(M{}, 200)
				return
			}
			continue
		}
		if owner == userID {
			count++
		}
		items = append(items, item)
	}
	if count >= 12 {
		fail(409, "Отключите уведомления на одном из старых устройств")
	}
	next := copyMap(a.db)
	next["pushSubscriptions"] = append(items, M{"userId": userID, "subscription": subscription})
	a.save(next)
	c.json(M{}, 200)
}

func (a *App) supportMessage(c *Request) {
	text := checkedMessageText(c.Input)
	if !truth(c.User["lineId"]) || text == "" || chatTextLength(text) > 1500 {
		fail(400, "Напишите сообщение до 1500 символов")
	}
	var clientID any
	if candidate := str(c.Input["id"]); chatClientID.MatchString(candidate) {
		clientID = candidate
	}
	userID := str(c.User["id"])
	tickets := rows(a.db["supportTickets"])
	open := 0
	for _, ticket := range tickets {
		if str(ticket["userId"]) == userID {
			if !truth(ticket["closed"]) {
				open++
			}
			if clientID != nil && str(ticket["clientId"]) == clientID {
				c.json(M{}, 200)
				return
			}
		}
	}
	subjectID := str(first(c.Input["subjectId"], c.Input["peerId"]))
	if subjectID != "" && (!chatID.MatchString(subjectID) || a.reportedConversation(userID, subjectID) == nil) {
		fail(404, "Пользователь не найден")
	}
	if open >= 5 {
		fail(429, "Сначала дождитесь ответа по открытым обращениям")
	}
	a.limitChatSend(c)
	next := copyMap(a.db)
	next["supportTickets"] = append(slices.Clone(tickets), M{
		"id": id(), "clientId": clientID, "userId": userID, "subjectId": subjectID, "text": text, "time": nowMS(),
	})
	a.saveChatItem(next, c, rows(next["supportTickets"])[len(tickets)])
	a.signalChat(userID)
	c.json(M{}, 201)
}

func (a *App) markChatNotices(c *Request) {
	userID := str(c.User["id"])
	requested := make(map[string]bool)
	ids := vals(c.Input["ids"])
	for _, id := range ids[:min(50, len(ids))] {
		requested[str(id)] = true
	}
	nextItems := slices.Clone(rows(a.db["notifications"]))
	changed := false
	for i, notice := range nextItems {
		if str(notice["userId"]) == userID && !truth(notice["read"]) && requested[str(notice["id"])] {
			nextItems[i] = copyMap(notice)
			nextItems[i]["read"] = true
			changed = true
		}
	}
	if changed {
		next := copyMap(a.db)
		next["notifications"] = nextItems
		a.save(next)
	}
	c.json(M{}, 200)
}

func (a *App) writeChatMessage(c *Request) {
	if !truth(c.User["lineId"]) || incompleteCoach(c.User) {
		fail(403, "Войдите в аккаунт, чтобы пользоваться сообщениями")
	}
	userID := str(c.User["id"])
	peer := a.chatPeer(c.User, str(c.Input["peer"]))
	peerID := str(peer["id"])
	conversation := a.chatWith(c.User, peer)
	if c.Coach && conversation == nil {
		fail(404, "Диалог ещё не начат")
	}
	messages := rows(conversation["messages"])
	if c.Path == "/api/chat/read" {
		through := str(c.Input["through"])
		index := slices.IndexFunc(messages, func(message M) bool {
			return str(message["id"]) == through && str(message["sender"]) != userID
		})
		updated := slices.Clone(messages)
		changed := false
		for i := 0; i <= index; i++ {
			if str(messages[i]["sender"]) != userID && !truth(messages[i]["readAt"]) {
				updated[i] = copyMap(messages[i])
				updated[i]["readAt"] = nowMS()
				changed = true
			}
		}
		if changed {
			conversations := slices.Clone(rows(a.db["conversations"]))
			for i, item := range conversations {
				if chatOther(item, userID) == peerID {
					conversations[i] = copyMap(item)
					conversations[i]["messages"] = updated
					break
				}
			}
			next := copyMap(a.db)
			next["conversations"] = conversations
			a.save(next)
			a.signalChat(userID, peerID)
		}
		c.json(M{}, 200)
		return
	}
	text := checkedMessageText(c.Input)
	if text == "" || chatTextLength(text) > 1500 {
		fail(400, "Напишите сообщение до 1500 символов")
	}
	messageID := str(c.Input["id"])
	for _, message := range messages {
		if str(message["sender"]) == userID && str(message["id"]) == messageID {
			c.json(M{}, 200)
			return
		}
	}
	if !chatClientID.MatchString(messageID) {
		messageID = id()
	}
	if own, other := a.chatBlockState(userID, peerID); own || other || truth(peer["banned"]) {
		fail(403, "В этом диалоге нельзя отправлять сообщения")
	}
	a.limitChatSend(c)
	now := nowMS()
	next := copyMap(a.db)
	message := M{"id": messageID, "sender": userID, "text": text, "time": now}
	next["conversations"] = a.appendChatMessage(c.User, peer, message)
	a.saveChatItem(next, c, message)
	a.signalChat(userID, peerID)
	a.notifyPush(peerID, "Новое сообщение в чате.", "chat/"+userID)
	c.json(M{}, 201)
}

func (a *App) handleChat(c *Request) bool {
	if c.Method == http.MethodGet {
		return a.readChatEndpoints(c)
	}
	if c.Method != http.MethodPost {
		return false
	}
	if c.Path == "/api/moderation/review" || c.Path == "/api/moderation/respond" || c.Path == "/api/moderation/chat/send" || c.Path == "/api/moderation/account" || c.Path == "/api/moderation/profile-details" || c.Path == "/api/moderation/profile-media" || c.Path == "/api/moderation/manage-account" || c.Path == "/api/moderation/profile" || c.Path == "/api/moderation/booking" {
		a.writeModeration(c)
		return true
	}
	switch c.Path {
	case "/api/push/android", "/api/push/subscribe", "/api/push/unsubscribe", "/api/notifications/read", "/api/support", "/api/presence", "/api/chat/send", "/api/chat/read", "/api/chat/block":
		if c.User == nil {
			fail(401, "Сначала войдите в аккаунт")
		}
	default:
		return false
	}
	if c.Path == "/api/chat/send" || c.Path == "/api/support" {
		now := time.Now()
		a.checkChatBan(c, now)
		kinds := 0
		if c.document != nil {
			kinds++
		}
		if _, ok := c.Input["imageWebp"]; ok {
			kinds++
		}
		if raw, ok := c.Input["location"]; ok {
			if c.Path != "/api/chat/send" {
				fail(400, "Точку можно отправить только собеседнику")
			}
			c.Input["location"] = chatPoint(raw)
			kinds++
		}
		if kinds > 1 {
			fail(400, "Выберите одно вложение")
		}
		for _, field := range []string{"photoId", "file", "document", "fileId", "sender", "admin", "userId", "readAt", "training"} {
			if _, has := c.Input[field]; has {
				a.invalidChatUpload(c, now)
				fail(400, "Недопустимые поля сообщения")
			}
		}
		if raw, exists := c.Input["imageWebp"]; exists && str(raw) == "" {
			a.invalidChatUpload(c, now)
			fail(400, "Неверный формат фотографии")
		}
	}
	switch c.Path {
	case "/api/push/android":
		a.registerAndroidPush(c)
	case "/api/push/subscribe", "/api/push/unsubscribe":
		a.chatPushSetup(c)
	case "/api/notifications/read":
		a.markChatNotices(c)
	case "/api/support":
		a.supportMessage(c)
	case "/api/presence":
		a.touchPresence(c.User)
		c.json(M{}, 200)
	case "/api/chat/block":
		a.writeChatBlock(c)
	case "/api/chat/send", "/api/chat/read":
		a.writeChatMessage(c)
	}
	return true
}
