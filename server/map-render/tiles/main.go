// Moscow-only gateway. Neither client bundles nor public paths contain the provider key.
package main

import (
	"bytes"
	"io"
	"log"
	"math"
	"net/http"
	"net/url"
	"os"
	"regexp"
	"strconv"
	"strings"
	"sync/atomic"
	"time"
)

const endpoint = "https://tile0.maps.2gis.com/v2/tiles/online_hd/"
const keyPath = "/opt/svoy-temp/2gis.key"

var path = regexp.MustCompile(`^/map/dgis/([0-9]{2})/([0-9]{1,6})/([0-9]{1,6})\.png$`)
var token = regexp.MustCompile(`^[a-zA-Z0-9_-]{20,128}$`)

func inMoscow(z, x, y int) bool {
	if z < 10 || z > 19 {
		return false
	}
	n := math.Exp2(float64(z))
	tx := func(lon float64) int { return int(n * (lon + 180) / 360) }
	ty := func(lat float64) int { return int(n * (1 - math.Asinh(math.Tan(lat*math.Pi/180))/math.Pi) / 2) }
	return x >= tx(36.9) && x <= tx(38.25) && y >= ty(56.12) && y <= ty(55.35)
}

type gateway struct {
	keyFile string
	client  *http.Client
	slots   chan struct{}
	pause   atomic.Int64
}

func (g *gateway) ServeHTTP(w http.ResponseWriter, r *http.Request) {
	w.Header().Set("Access-Control-Allow-Origin", "*")
	w.Header().Set("Cache-Control", "no-store")
	w.Header().Set("X-Content-Type-Options", "nosniff")
	if r.Method != "GET" || r.URL.RawQuery != "" {
		w.WriteHeader(400)
		return
	}
	file, err := os.ReadFile(g.keyFile)
	key := strings.TrimSpace(string(file))
	enabled := err == nil && token.MatchString(key) && g.pause.Load() <= time.Now().Unix()
	if r.URL.Path == "/map/dgis/status.json" {
		w.Header().Set("Content-Type", "application/json")
		io.WriteString(w, `{"enabled":`+strconv.FormatBool(enabled)+"}")
		return
	}
	match := path.FindStringSubmatch(r.URL.Path)
	if match == nil {
		w.WriteHeader(404)
		return
	}
	z, _ := strconv.Atoi(match[1])
	x, _ := strconv.Atoi(match[2])
	y, _ := strconv.Atoi(match[3])
	if !inMoscow(z, x, y) {
		w.WriteHeader(404)
		return
	}
	if !enabled {
		w.WriteHeader(503)
		return
	}
	select {
	case g.slots <- struct{}{}:
		defer func() { <-g.slots }()
	case <-r.Context().Done():
		return
	case <-time.After(2 * time.Second):
		w.WriteHeader(503)
		return
	}
	if g.pause.Load() > time.Now().Unix() {
		w.WriteHeader(503)
		return
	}
	// Construct a fresh request, never forward cookies, user coordinates or credentials.
	req, err := http.NewRequestWithContext(r.Context(), "GET", endpoint+strings.Join(match[1:], "/")+".png?key="+url.QueryEscape(key), nil)
	if err != nil {
		w.WriteHeader(502)
		return
	}
	resp, err := g.client.Do(req)
	if err != nil {
		w.WriteHeader(502)
		return
	}
	defer resp.Body.Close()
	if resp.StatusCode == 401 || resp.StatusCode == 403 || resp.StatusCode == 429 {
		g.pause.Store(time.Now().Unix() + 45)
		log.Printf("2GIS unavailable (HTTP %d)", resp.StatusCode)
	}
	if resp.StatusCode != 200 || !strings.HasPrefix(resp.Header.Get("Content-Type"), "image/png") {
		w.WriteHeader(502)
		return
	}
	const limit = 2 << 20
	data, err := io.ReadAll(io.LimitReader(resp.Body, limit+1))
	if err != nil || len(data) > limit || !bytes.HasPrefix(data, []byte("\x89PNG\r\n\x1a\n")) {
		w.WriteHeader(502)
		return
	}
	w.Header().Set("Content-Type", "image/png")
	w.Write(data)
}

func main() {
	client := &http.Client{Timeout: 5 * time.Second, CheckRedirect: func(*http.Request, []*http.Request) error { return http.ErrUseLastResponse }}
	server := http.Server{Addr: "127.0.0.1:19482", Handler: &gateway{keyFile: keyPath, client: client, slots: make(chan struct{}, 16)}, ReadHeaderTimeout: 4 * time.Second, WriteTimeout: 9 * time.Second, IdleTimeout: 30 * time.Second}
	log.Fatal(server.ListenAndServe())
}
