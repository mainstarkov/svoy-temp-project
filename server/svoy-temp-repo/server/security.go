package main

import (
	"net/http"
	"net/netip"
	"os"
	"strings"
	"sync"
	"time"
)

func securityHeaders(w http.ResponseWriter) {
	w.Header().Set("X-Content-Type-Options", "nosniff")
	w.Header().Set("X-Frame-Options", "DENY")
	w.Header().Set("Content-Security-Policy", "frame-ancestors 'none'; object-src 'none'; base-uri 'self'")
	w.Header().Set("Referrer-Policy", "same-origin")
	w.Header().Set("Permissions-Policy", "camera=(self), microphone=(), payment=()")
}

// Guest views are public and each new viewer can cause a database write.
type viewBudget struct {
	mu      sync.Mutex
	minute  int64
	total   int
	clients map[string]int
}

func (budget *viewBudget) allow(address string, now time.Time) bool {
	if ip, err := netip.ParseAddr(address); err == nil {
		ip = ip.Unmap()
		if ip.Is6() {
			address = netip.PrefixFrom(ip, 64).Masked().String()
		} else {
			address = ip.String()
		}
	}
	budget.mu.Lock()
	defer budget.mu.Unlock()
	minute := now.Unix() / 60
	if budget.clients == nil || budget.minute != minute {
		budget.minute = minute
		budget.total = 0
		budget.clients = make(map[string]int)
	}
	if budget.total >= 300 || budget.clients[address] >= 30 {
		return false
	}
	budget.total++
	budget.clients[address]++
	return true
}

const defaultAdminOrigin = "https://admin.svtp.duckdns.org"

// Use the same boundary for login, session recovery and moderation.
func (c *Request) adminSurface() bool {
	origin := adminOrigin()
	if origin == "" {
		origin = defaultAdminOrigin
	}
	return c.Origin == origin
}

func adminOrigin() string {
	return strings.TrimRight(strings.TrimSpace(os.Getenv("ADMIN_APP_URL")), "/")
}

func coachRequest(r *http.Request) bool {
	switch strings.ToLower(r.Host) {
	case "coach.svtp.duckdns.org", "trener.svtp.duckdns.org":
		return true
	case "svtp.duckdns.org", "athlete.svtp.duckdns.org", "admin.svtp.duckdns.org":
		return false
	default:
		return r.Header.Get("X-Svoy-App") == "coach"
	}
}
