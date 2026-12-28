const winterCoaches = (() => {
  const data = {
  "until": "2027-01-15T00:00:00+03:00",
  "profiles": [
    {
      "id": "winter-demo-0",
      "name": "Анна Лебедева",
      "sport": "Йога",
      "place": "Чистые пруды",
      "price": 1800,
      "specialty": "Мягкая растяжка и баланс для начинающих",
      "point": [
        55.76499,
        37.638293
      ],
      "samplePhoto": "/map/winter/face-0.webp"
    },
    {
      "id": "winter-demo-1",
      "name": "Илья Соколов",
      "sport": "Бокс",
      "place": "Динамо",
      "price": 2500,
      "specialty": "Постановка удара, работа ног и защита",
      "point": [
        55.789704,
        37.558212
      ],
      "samplePhoto": "/map/winter/face-1.webp"
    },
    {
      "id": "winter-demo-2",
      "name": "Вера Орлова",
      "sport": "Бег",
      "place": "Воробьевы горы",
      "price": 1500,
      "specialty": "Подготовка к первым пяти километрам",
      "point": [
        55.709169,
        37.557293
      ],
      "samplePhoto": "/map/winter/face-2.webp"
    },
    {
      "id": "winter-demo-3",
      "name": "Михаил Зорин",
      "sport": "Плавание",
      "place": "Автозаводская",
      "price": 2200,
      "specialty": "Кроль, дыхание и уверенность в воде",
      "point": [
        55.706634,
        37.657008
      ],
      "samplePhoto": "/map/winter/face-3.webp"
    },
    {
      "id": "winter-demo-4",
      "name": "Мария Зайцева",
      "sport": "Фитнес",
      "place": "Сокольники",
      "price": 2000,
      "specialty": "Силовые тренировки с акцентом на технику",
      "point": [
        55.789282,
        37.679895
      ],
      "samplePhoto": "/map/winter/face-4.webp"
    },
    {
      "id": "winter-demo-5",
      "name": "Андрей Власов",
      "sport": "Теннис",
      "place": "Парк Победы",
      "price": 3000,
      "specialty": "Подача и тактика игры на задней линии",
      "point": [
        55.735679,
        37.516865
      ],
      "samplePhoto": "/map/winter/face-5.webp"
    }
  ]
}
  return () => Date.now() < Date.parse(data.until) ? data.profiles : [];
})();
