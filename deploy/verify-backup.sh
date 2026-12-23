#!/usr/bin/env bash
# Проба восстановления. Копия, которую ни разу не восстанавливали, — это надежда, а не копия.
# Скрипт поднимает отдельную временную базу, восстанавливает в неё копию и запускает на ней
# приложение. Рабочую базу и рабочий журнал удалений не трогает; временные контейнеры без сети.
#
#   deploy/verify-backup.sh                       последняя копия на сервере, ключи из .env
#   deploy/verify-backup.sh db-….dump             конкретная копия
#   BACKUP_AGE_IDENTITY=/root/kismet-backup.key deploy/verify-backup.sh db-….dump.age
#       зашифрованная копия, скачанная из хранилища вне сервера
#   VERIFY_KEYS_FILE=/root/kismet-keys.env deploy/verify-backup.sh
#       ключи шифрования (KISMET_DATA_KEY, KISMET_INDEX_KEY) не из .env, а из копии, которую владелец
#       хранит вне сервера: так проверяется, что и эта копия ключей верная
#
# Что проверяется:
#   1) копия восстанавливается в чистую базу без ошибок;
#   2) приложение запускается на восстановленной базе: миграции применяются, ключи шифрования
#      подходят к данным (иначе оно не стартует — KeyCheck), ответ «готово»;
#   3) журнал удалений применяется: сколько записей пришлось стереть заново;
#   4) если задан BACKUP_REMOTE — вне сервера есть копия не старше двух суток.
#
# cron, раз в неделю (вс 21:40 UTC):
#   40 21 * * 0  root /opt/kismet/deploy/verify-backup.sh >> /var/log/kismet-backup.log 2>&1
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
# shellcheck source=deploy/lib.sh
source "$ROOT/deploy/lib.sh"

BACKUP_DIR="$(setting BACKUP_DIR /var/backups/kismet)"
BACKUP_REMOTE="$(setting BACKUP_REMOTE)"
keys_file="${VERIFY_KEYS_FILE:-$ROOT/.env}"
db_check=kismet-restore-check-db
app_check=kismet-restore-check-app

dump="${1:-}"
if [[ -z "$dump" ]]; then
	dump="$(find "$BACKUP_DIR" -maxdepth 1 -type f -name 'db-*.dump' -printf '%f\n' 2> /dev/null | sort -r | head -n 1)"
	[[ -n "$dump" ]] || { echo "В $BACKUP_DIR нет ни одной копии (db-*.dump)"; exit 1; }
	dump="$BACKUP_DIR/$dump"
fi
[[ -f "$dump" ]] || { echo "Файл не найден: $dump"; exit 1; }
[[ -f "$keys_file" ]] || { echo "Файл с ключами не найден: $keys_file"; exit 1; }
key() { sed -n "s/^$1=//p" "$keys_file" | tail -n 1 | tr -d '\r'; }
[[ -n "$(key KISMET_DATA_KEY)" && -n "$(key KISMET_INDEX_KEY)" ]] \
	|| { echo "В $keys_file нет KISMET_DATA_KEY или KISMET_INDEX_KEY"; exit 1; }

# Контейнеры, оставшиеся от прерванной прошлой пробы
remove_containers() { docker rm -f -v "$app_check" "$db_check" > /dev/null 2>&1 || true; }
remove_containers
# Расшифрованная копия — личные данные: временная папка только для владельца, в конце удаляется
umask 077
tmp="$(mktemp -d)"
trap 'remove_containers; rm -rf "$tmp"' EXIT

echo "$(now) проба восстановления: $(basename "$dump")"
if [[ "$dump" == *.age ]]; then
	decrypt "$dump" "$tmp/db.dump"
	dump="$tmp/db.dump"
fi

# Временная база: без сети (--network none) и без тома — исчезает вместе с контейнером
docker run -d --name "$db_check" --network none -e POSTGRES_USER=kismet -e POSTGRES_DB=kismet \
	-e POSTGRES_PASSWORD=check postgres:18 > /dev/null
# По TCP отвечает только готовый сервер: во время первичной настройки Postgres слушает лишь сокет
for _ in $(seq 1 60); do
	docker exec "$db_check" pg_isready -q -h 127.0.0.1 -U kismet -d kismet && break
	sleep 1
done
docker exec -i "$db_check" pg_restore -U kismet -d kismet --no-owner --no-privileges < "$dump"
echo "  1) копия восстановилась в чистую базу"

sql() { "$@" psql -U kismet -d kismet -tAc "$query" < /dev/null; }
query="select coalesce(max(installed_rank), 0) || ' миграций, последняя ' || coalesce(max(version) filter (where installed_rank = (select max(installed_rank) from flyway_schema_history)), '—') from flyway_schema_history"
echo "     схема в копии: $(sql docker exec "$db_check")"
for table in users profiles answers photos pairs consents audit_log; do
	query="select count(*) from $table"
	printf '     %-10s в копии %s, в рабочей базе %s\n' "$table" "$(sql docker exec "$db_check")" "$(sql "${compose[@]}" exec -T db)"
done

# Журнал удалений — копия, только на чтение для этой пробы (личных данных в нём нет)
read_journal > "$tmp/erasure.log"
chmod 755 "$tmp" && chmod 644 "$tmp/erasure.log"
# Приложение — в сети временной базы (--network container:…): видит только её, наружу выйти не может.
# Ключи — из файла ключей, пароль базы — проверочный
{
	echo "SPRING_PROFILES_ACTIVE=prod"
	echo "SPRING_DOCKER_COMPOSE_ENABLED=false"
	echo "SPRING_DATASOURCE_URL=jdbc:postgresql://127.0.0.1:5432/kismet"
	echo "SPRING_DATASOURCE_USERNAME=kismet"
	echo "SPRING_DATASOURCE_PASSWORD=check"
	echo "KISMET_DATA_KEY=$(key KISMET_DATA_KEY)"
	echo "KISMET_INDEX_KEY=$(key KISMET_INDEX_KEY)"
	echo "KISMET_ERASURE_JOURNAL=/journal/erasure.log"
} > "$tmp/app.env"
# Тот же образ, что работает сейчас (метка — как в compose.prod.yaml)
docker run -d --name "$app_check" --network "container:$db_check" --env-file "$tmp/app.env" \
	-v "$tmp/erasure.log:/journal/erasure.log:ro" "kismet-app:$(setting APP_TAG current)" > /dev/null
rm -f "$tmp/app.env"

status=1
for _ in $(seq 1 90); do
	if ready "$app_check"; then
		status=0
		break
	fi
	[[ "$(docker inspect --format '{{.State.Running}}' "$app_check" 2> /dev/null)" == true ]] || break
	sleep 2
done
if (( status != 0 )); then
	# Самая частая причина — не те ключи шифрования: её приложение называет прямо (KeyCheck)
	reason="$(docker logs "$app_check" 2>&1 | grep -o 'KISMET_[A-Z]*_KEY не подходит к этой базе' | head -n 1 || true)"
	if [[ -n "$reason" ]]; then
		echo "  2) ПРИЛОЖЕНИЕ НЕ ЗАПУСТИЛОСЬ на восстановленной базе: $reason (ключи из $keys_file)"
	else
		echo "  2) ПРИЛОЖЕНИЕ НЕ ЗАПУСТИЛОСЬ на восстановленной базе. Конец его лога:"
		docker logs --tail 25 "$app_check" 2>&1 | cut -c1-600
	fi
	echo "$(now) ПРОБА НЕ ПРОЙДЕНА"
	exit 1
fi
echo "  2) приложение запустилось на восстановленной базе: миграции применились, ключи подходят"
replayed="$(docker logs "$app_check" 2>&1 | grep -o 'По журналу удалений заново стёрто записей: [0-9]*' | grep -o '[0-9]*$' || true)"
echo "  3) журнал удалений: записей в журнале $(wc -l < "$tmp/erasure.log"), стёрто заново в копии ${replayed:-0}"

if [[ -n "$BACKUP_REMOTE" ]]; then
	need rclone "apt-get install -y rclone"
	if [[ -n "$(rclone lsf --files-only --max-age 2d --include 'db-*.dump.age' "$BACKUP_REMOTE")" ]]; then
		echo "  4) вне сервера ($BACKUP_REMOTE) есть копия не старше двух суток"
	else
		echo "  4) ВНЕ СЕРВЕРА ($BACKUP_REMOTE) НЕТ копии моложе двух суток — отправка копий не работает"
		status=1
	fi
else
	echo "  4) копия вне сервера не настроена (BACKUP_REMOTE пуст)"
fi

(( status == 0 )) && echo "$(now) проба пройдена" || echo "$(now) ПРОБА НЕ ПРОЙДЕНА"
exit "$status"
