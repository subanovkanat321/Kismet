#!/usr/bin/env bash
# Откат на прежнюю версию сайта одной командой:
#   bash /opt/kismet/deploy/rollback.sh
#
# Возвращает образы, сохранённые последним update.sh (kismet-app:previous, kismet-nginx:previous).
# Повторный запуск возвращает обратно — версии меняются местами.
# База не откатывается: новые колонки и таблицы прежней версии не мешают (миграции только
# добавляют). Если обновление испортило данные — восстановление из копии: deploy/restore.sh
# Исключение: через миграцию V21 (знакомство без менеджера) откат не работает — она удаляет и
# переименовывает колонки. К версии до V21 возвращает только восстановление из копии (docs/DEPLOY.md).
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
cd "$ROOT"
# shellcheck source=deploy/lib.sh
source "$ROOT/deploy/lib.sh"

exec 8> /tmp/kismet-deploy.lock
flock -n 8 || { echo "Обновление или откат уже идёт"; exit 1; }

image_id() { docker image inspect --format '{{.Id}}' "$1" 2> /dev/null || true; }
swap() {
	local name="$1" current previous
	current="$(image_id "$name:current")"
	previous="$(image_id "$name:previous")"
	[[ -n "$previous" ]] || return 0
	docker tag "$previous" "$name:current"
	[[ -n "$current" ]] && docker tag "$current" "$name:previous"
	return 0
}

[[ -n "$(image_id kismet-app:previous)" ]] \
	|| { echo "Прежней версии нет: откат возможен после обновления через deploy/update.sh"; exit 1; }
[[ "$(image_id kismet-app:previous)" != "$(image_id kismet-app:current)" ]] \
	|| { echo "Сайт уже работает на этой версии."; exit 0; }

say "Откат на прежнюю версию"
swap kismet-app
swap kismet-nginx
if "${compose[@]}" up -d --no-build --wait --wait-timeout 300; then
	"${compose[@]}" ps
	echo
	echo "Готово: сайт работает на прежней версии. Вернуть новую: bash $ROOT/deploy/rollback.sh"
else
	# Прежняя версия не поднялась — метки обратно
	swap kismet-app
	swap kismet-nginx
	"${compose[@]}" up -d --no-build --wait --wait-timeout 300 || true
	echo "Прежняя версия не поднялась — метки возвращены. Смотрите лог: docker compose -f compose.prod.yaml --env-file .env logs app"
	exit 1
fi
