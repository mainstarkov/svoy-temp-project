package main

import (
	"fmt"
	"net"
	"net/http"
	"net/http/httputil"
	"net/netip"
	"net/url"
	"os"
	"path/filepath"
	"strings"
	"time"
)

func clientIP(request *http.Request) string {
	address, _, _ := net.SplitHostPort(request.RemoteAddr)
	peer, err := netip.ParseAddr(address)
	if err == nil && peer.IsLoopback() {
		chain := strings.Split(request.Header.Get("X-Forwarded-For"), ",")
		for index := len(chain) - 1; index >= 0; index-- {
			if ip, err := netip.ParseAddr(strings.TrimSpace(chain[index])); err == nil {
				return ip.String()
			}
		}
	}
	return address
}

func coachGateway() error {
	target, err := url.Parse(env("SVOY_API_ORIGIN", "http://127.0.0.1:4182"))
	if err != nil || target.Host == "" || (target.Scheme != "http" && target.Scheme != "https") {
		return fmt.Errorf("invalid SVOY_API_ORIGIN")
	}
	landing := filepath.Join(env("SVOY_COACH_DIR", "."), "index.html")
	if _, err = os.Stat(landing); err != nil {
		return err
	}
	transport := http.DefaultTransport.(*http.Transport).Clone()
	transport.ResponseHeaderTimeout = 15 * time.Second
	proxy := &httputil.ReverseProxy{Transport: transport, Rewrite: func(pr *httputil.ProxyRequest) {
		pr.SetURL(target)
		pr.Out.Host = pr.In.Host
		pr.Out.Header.Set("X-Svoy-App", "coach")
		pr.Out.Header.Del("X-Svoy-Client-IP")
		pr.Out.Header.Set("X-Forwarded-For", clientIP(pr.In))
	}, ErrorHandler: func(w http.ResponseWriter, _ *http.Request, _ error) {
		http.Error(w, "Сервис временно недоступен. Попробуйте ещё раз.", http.StatusBadGateway)
	}}
	handler := http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if (r.Method == "GET" || r.Method == "HEAD") && r.URL.Path == "/" {
			securityHeaders(w)
			if strings.HasSuffix(r.Host, ".svtp.duckdns.org") {
				w.Header().Set("Strict-Transport-Security", "max-age=31536000")
			}
			w.Header().Set("Cache-Control", "no-cache")
			http.ServeFile(w, r, landing)
			return
		}
		proxy.ServeHTTP(w, r)
	})
	return serve(&http.Server{Addr: "127.0.0.1:" + env("PORT", "4183"), Handler: handler, ReadHeaderTimeout: 5 * time.Second, ReadTimeout: 20 * time.Second, IdleTimeout: 60 * time.Second, MaxHeaderBytes: 32768})
}
