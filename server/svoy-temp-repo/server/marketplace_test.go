package main

import "testing"

func completeMarketplaceFixture(u M) {
	u["marketplaceSubmitted"] = true
	u["birthYear"] = 1990
	u["photo"] = "fixture"
	u["certificate"] = "fixture"
	c := obj(u["coach"])
	for k, v := range (M{"firstName": "Иван", "lastName": "Иванов", "place": "Динамо", "sport": "Бокс", "specialty": "Бокс", "skills": "ОФП", "workHistory": "Клуб", "years": 3, "travel": 0, "certificates": "Тренер"}) {
		if _, ok := c[k]; !ok {
			c[k] = v
		}
	}
}
func TestMarketplaceGate(t *testing.T) {
	u := M{"coach": M{}, "lineId": "id", "review": M{"status": "approved"}}
	completeMarketplaceFixture(u)
	if !published(u) {
		t.Fatal(marketplaceMissing(u))
	}
	delete(u, "marketplaceSubmitted")
	if published(u) {
		t.Fatal("unsubmitted")
	}
	u["marketplaceSubmitted"] = true
	u["review"] = M{"status": "pending"}
	if published(u) {
		t.Fatal("pending")
	}
	u["review"] = M{"status": "approved"}
	delete(u, "certificate")
	if published(u) || reviewOf(u)["status"] != "draft" {
		t.Fatal("missing proof")
	}
}
