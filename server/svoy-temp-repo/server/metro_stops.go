package main

// metroStops is an ordered list. Older clients still use the first station.
// Only directory names and lines are persisted, never the device location.
func (a *App) metroStops(input, previous M, field, primary, line string) []M {
	raw, supplied := input["metroStops"]
	if !supplied {
		if primary != "" && primary == str(previous[field]) {
			saved := rows(previous["metroStops"])
			if len(saved) > 0 && (line == "" || line == str(saved[0]["line"])) {
				return saved
			}
		}
		return []M{}
	}
	items, ok := raw.([]any)
	if !ok || len(items) > len(a.metroData) || (len(items) == 0) != (primary == "") {
		fail(400, "Проверьте выбранные станции")
	}
	seen := map[[2]string]bool{}
	out := make([]M, 0, len(items))
	for i, item := range items {
		stop := obj(item)
		name, validName := stop["name"].(string)
		branch, validLine := stop["line"].(string)
		key := [2]string{name, branch}
		if !validName || !validLine || seen[key] || (i == 0 && (name != primary || line != "" && branch != line)) {
			fail(400, "Проверьте станцию и линию метро")
		}
		for _, s := range a.metroData {
			if len(s) >= 4 && s[0] == name && s[3] == branch {
				seen[key] = true
				out = append(out, M{"name": name, "line": branch})
				break
			}
		}
		if !seen[key] {
			fail(400, "Станция на этой линии не найдена")
		}
	}
	return out
}
