#!/usr/bin/env bash
# Общие функции скриптов deploy/. Подключается через source, сам не запускается.

ROOT="${ROOT:-$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)}"
compose=(docker compose -f "$ROOT/compose.prod.yaml" --env-file "$ROOT/.env")

say() { printf '\n\033[1;32m==> %s\033[0m\n' "$*"; }
now() { date -u +%FT%TZ; }

# Одна переменная из .env, без source: source выполнил бы .env как скрипт
env_value() { [[ -f "$ROOT/.env" ]] && sed -n "s/^$1=//p" "$ROOT/.env" | tail -n 1 | tr -d '\r'; }

# Настройка: из окружения, иначе из .env, иначе значение по умолчанию
setting() {
	local name="$1" default="${2:-}" value
	value="${!name:-}"
	[[ -n "$value" ]] || value="$(env_value "$name" || true)"
	echo "${value:-$default}"
}

need() { command -v "$1" > /dev/null 2>&1 || { echo "Не найдена программа $1. Установить: $2"; exit 1; }; }

app_running() { [[ -n "$("${compose[@]}" ps -q --status running app 2> /dev/null)" ]]; }

# Журнал удалений из тома приложения — на стандартный вывод. Журнала ещё нет (никто ничего
# не удалял) — пустой вывод. Приложение остановлено — читает временный контейнер с тем же томом
read_journal() {
	local script='if [ -f /app/journal/erasure.log ]; then cat /app/journal/erasure.log; fi'
	if app_running; then
		"${compose[@]}" exec -T app sh -c "$script" < /dev/null
	else
		"${compose[@]}" run --rm --no-deps -T --entrypoint sh app -c "$script" < /dev/null
	fi
}

# Расшифровать копию (.age) во временный файл. Закрытый ключ — файл из BACKUP_AGE_IDENTITY:
# на сервере он не хранится, владелец приносит его на время восстановления
decrypt() {
	local from="$1" to="$2" identity
	identity="$(setting BACKUP_AGE_IDENTITY)"
	need age "apt-get install -y age"
	[[ -n "$identity" && -f "$identity" ]] || {
		echo "Копия зашифрована. Укажите файл закрытого ключа: BACKUP_AGE_IDENTITY=/путь/к/ключу $0 …"
		exit 1
	}
	age -d -i "$identity" -o "$to" "$from" || { echo "Не расшифровалось: не тот ключ или файл повреждён"; exit 1; }
}

# Приложение отвечает «готово»? Тот же запрос, что в healthcheck (compose.prod.yaml)
ready() {
	docker exec "$1" bash -c "exec 3<>/dev/tcp/127.0.0.1/8080 && printf 'GET /actuator/health/readiness HTTP/1.0\r\nHost: localhost\r\n\r\n' >&3 && grep -q '\"status\":\"UP\"' <&3" > /dev/null 2>&1
}
