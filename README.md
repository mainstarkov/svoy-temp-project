# Свой темп

Сервис поиска тренеров рядом с метро, записи на занятия и общения. В репозитории собран исходный код сайта, серверных сервисов и двух Android-приложений.

- Сайт спортсмена: https://svtp.duckdns.org/
- Кабинет тренера: https://coach.svtp.duckdns.org/
- Административный кабинет: адрес предоставляется администратору отдельно.

## Состав проекта

- `server/svoy-temp-repo/server/` — сервер приложения на Go, SQLite и отдельный сервис авторизации в `auth/`.
- `server/svoy-temp-repo/aspart-house/` — сайт и интерфейс кабинета.
- `server/svoy-temp-repo/coach-web/` — страницы для тренеров.
- `server/map-render/` — ресурсы и сервис карты.
- `server/edge/` — сервис ограничения запросов.
- `apps/android-common/` — общий Android-проект спортсмена и тренера.

## Проверка

Требуется Go версии, указанной в `go.mod`:

```sh
(cd server/svoy-temp-repo/server && go test ./...)
(cd server/svoy-temp-repo/server/auth && go test ./...)
node --check server/svoy-temp-repo/aspart-house/app.js
```

Для Android откройте `apps/android-common` в Android Studio. Проект использует Android SDK 35. Редакцию можно выбрать параметром `-PcoachEdition=false` для спортсмена или `-PcoachEdition=true` для тренера.

Для развёртывания нужны собственные настройки сервисов, базы, Firebase и ключи подписи. Секреты, реальные данные пользователей, локальные конфигурации и готовые APK в репозиторий не включены.
