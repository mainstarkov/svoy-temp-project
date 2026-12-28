package main

import (
	"crypto/sha256"
	"net/http"
	"net/netip"
	"path"
	"strings"
	"sync"
	"time"
)

type bucket struct {
	left float64
	last time.Time
}
type key struct {
	id    [32]byte
	class string
}
type limiter struct {
	sync.Mutex
	entries map[key]bucket
	sweep   time.Time
}

func (l *limiter) allow(id [32]byte, class string, burst, minute float64, now time.Time) bool {
	l.Lock()
	defer l.Unlock()
	if now.After(l.sweep) {
		for k, v := range l.entries {
			if now.Sub(v.last) > 10*time.Minute {
				delete(l.entries, k)
			}
		}
		l.sweep = now.Add(time.Minute)
	}
	k := key{id, class}
	b, ok := l.entries[k]
	if !ok {
		if len(l.entries) >= 100000 {
			return false
		}
		b.left = burst
	} else {
		b.left = min(burst, b.left+now.Sub(b.last).Minutes()*minute)
	}
	b.last = now
	pass := b.left >= 1
	if pass {
		b.left--
	}
	l.entries[k] = b
	return pass
}
func policy(p, method string) (string, float64, float64) {
	p = strings.ToLower(path.Clean(p))
	switch {
	case strings.HasPrefix(p, "/map/"):
		return "map", 200, 900
	case strings.HasSuffix(p, ".apk"):
		return "download", 48, 12
	case p == "/api/auth/phone/captcha" || p == "/api/account/phone/captcha" || p == "/api/auth/captcha/create":
		return "captcha", 6, 12
	case p == "/api/auth/phone/send" || p == "/api/account/phone/send" || p == "/api/auth/email/resend" || p == "/api/account/email/start":
		return "sendcode", 3, 4
	case p == "/api/account/phone/verify":
		// Status polling every 3.5 seconds; the auth service still limits OTP guesses per challenge.
		return "phonecheck", 8, 24
	case p == "/api/auth/phone/verify" || p == "/api/auth/captcha/verify" || p == "/api/auth/email/verify" || p == "/api/login":
		return "verify", 5, 6
	case p == "/api/auth/session" || p == "/api/auth/providers":
		return "session", 160, 240
	case strings.HasPrefix(p, "/api/auth/captcha/") && method == "GET", strings.HasPrefix(p, "/api/auth/factor/"), p == "/api/auth/android/complete":
		return "flow", 160, 240
	case strings.HasPrefix(p, "/api/auth/") || strings.HasPrefix(p, "/auth/"):
		return "auth", 16, 18
	case p == "/api/chat/send":
		return "chat", 8, 30
	case p == "/api/booking-availability":
		return "schedule", 15, 50
	case p == "/api/chat/events":
		return "events", 10, 20
	case method != "GET" && method != "HEAD" && (p == "/api/support" || p == "/api/bookings" || strings.Contains(p, "review") || strings.Contains(p, "feedback") || strings.Contains(p, "complaint")):
		return "submit", 5, 8
	case method != "GET" && method != "HEAD":
		return "write", 30, 100
	default:
		return "read", 110, 300
	}
}

// Shared ceilings apply only to expensive routes, leaving ordinary reads available.
func (l *limiter) shared(class string, now time.Time) bool {
	var system [32]byte
	switch class {
	case "captcha":
		return l.allow(system, "global-captcha", 200, 600, now)
	case "sendcode":
		return l.allow(system, "global-delivery", 100, 120, now)
	case "verify":
		return l.allow(system, "global-verify", 300, 900, now)
	default:
		return true
	}
}

func (l *limiter) ServeHTTP(w http.ResponseWriter, r *http.Request) {
	ip, err := netip.ParseAddr(r.Header.Get("X-Edge-Client"))
	if err != nil || ip.Zone() != "" {
		http.Error(w, "invalid client", 400)
		return
	}
	ip = ip.Unmap()
	if ip.Is6() {
		ip = netip.PrefixFrom(ip, 64).Masked().Addr()
	}
	id := sha256.Sum256(ip.AsSlice())
	now := time.Now()
	class, burst, rate := policy(r.URL.Path, r.Header.Get("X-Edge-Method"))
	// One Wi-Fi address can serve a whole class. Keep the smaller
	// cookie quotas and the auth service's per-account and OTP limits.
	networkBurst, networkRate := burst, rate
	switch class {
	case "captcha":
		networkBurst, networkRate = 160, 160
	case "sendcode":
		networkBurst, networkRate = 80, 80
	case "verify":
		if path.Clean(strings.ToLower(r.URL.Path)) != "/api/login" {
			networkBurst, networkRate = 240, 240
		}
	case "phonecheck":
		networkBurst, networkRate = 80, 240
	}
	ok := l.allow(id, "all", 850, 1300, now) && l.allow(id, class, networkBurst, networkRate, now)
	if ok && class != "map" && class != "read" {
		for _, name := range []string{"aspart", "aspart_coach", "line_session", "line_factor"} {
			if c, e := r.Cookie(name); e == nil && len(c.Value) > 8 {
				ok = ok && l.allow(sha256.Sum256([]byte(name+"="+c.Value)), class, burst, rate, now)
			}
		}
	}
	if !ok || !l.shared(class, now) {
		w.Header().Set("Retry-After", "15")
		w.Header().Set("Content-Type", "application/json; charset=utf-8")
		w.Header().Set("Cache-Control", "no-store")
		w.WriteHeader(429)
		w.Write([]byte(`{"error":"Слишком много запросов. Повторите через 15 секунд."}`))
		return
	}
	w.WriteHeader(204)
}
func main() {
	srv := http.Server{Addr: "127.0.0.1:19481", Handler: &limiter{entries: make(map[key]bucket)}, ReadHeaderTimeout: 4 * time.Second, ReadTimeout: 6 * time.Second, WriteTimeout: 6 * time.Second, IdleTimeout: 30 * time.Second, MaxHeaderBytes: 65536}
	panic(srv.ListenAndServe())
}
