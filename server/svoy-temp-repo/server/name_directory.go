package main

import (
	"embed"
	"net/http"
	"regexp"
)

//go:embed name_directory.json
var nameDirectory []byte

//go:embed name_prefixes/*.json
var namePrefixes embed.FS

var namePrefixFile = regexp.MustCompile("^(first|last|middle)-[0-9a-f]{4}\\.json$")

func serveNamePrefix(w http.ResponseWriter, r *http.Request, file string) {
	if !namePrefixFile.MatchString(file) {
		http.NotFound(w, r)
		return
	}
	data, err := namePrefixes.ReadFile("name_prefixes/" + file)
	if err != nil {
		http.NotFound(w, r)
		return
	}
	w.Header().Set("Content-Type", "application/json; charset=utf-8")
	w.Header().Set("Cache-Control", "public, max-age=3600")
	_, _ = w.Write(data)
}
