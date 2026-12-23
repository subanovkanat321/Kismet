#!/usr/bin/env bash
# Резервная копия базы. В базе всё, что есть у сервиса: анкеты, ответы, фото, пары, журнал действий.
#
#   deploy/backup.sh            полная копия: дамп базы и журнал удалений
#   deploy/backup.sh journal    только журнал удалений (он маленький, копируется часто)
#
# cron на сервере (часы сервера — UTC; 20:40 UTC = 02:40 по Бишкеку):
#   40 20 * * *  root /opt/kismet/deploy/backup.sh         >> /var/log/kismet-backup.log 2>&1
#   */5 * * * *  root /opt/kismet/deploy/backup.sh journal >> /var/log/kismet-backup.log 2>&1
#
# Настройки (окружение или .env):
#   BACKUP_DIR            куда класть копии на сервере                         (/var/backups/kismet)
#   BACKUP_KEEP_DAYS      сколько дней хранить копии на сервере, не больше 30   (7)
#   BACKUP_REMOTE         адрес rclone для копии вне сервера, например "r2:kismet-backups".
#                         Пусто — копии только на сервере и умрут вместе с ним
#   BACKUP_AGE_RECIPIENT  открытый ключ age (age1…). С сервера копия уходит только зашифрованной.
#                         Закрытого ключа на сервере нет: расшифровать копию может только владелец
#   BACKUP_REMOTE_PRUNE   on  — скрипт сам удаляет вне сервера копии старше 30 дней (по умолчанию);
#                         off — их удаляет само хранилище своим правилом, а ключу сервера
#                               удаление можно запретить (взломанный сервер не сотрёт историю)
#
# Почему 30 дней. Человеку обещано: после удаления анкеты его данные уходят из копий за 30 дней.
# Поэтому копия старше 30 дней удаляется всегда, даже если новая не получилась.
#
# Зачем журнал удалений. Копия базы помнит анкеты, которые человек уже удалил. При восстановлении
# приложение стирает их заново по журналу (docs/DEPLOY.md). Журнал лежит в своём томе, а его копия —
# рядом с копиями базы и вне сервера. Копируется каждые 5 минут: иначе удаление, сделанное между
# ночной копией и аварией, после восстановления вернулось бы.
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
# shellcheck source=deploy/lib.sh
source "$ROOT/deploy/lib.sh"

mode="${1:-full}"
BACKUP_DIR="$(setting BACKUP_DIR /var/backups/kismet)"
BACKUP_KEEP_DAYS="$(setting BACKUP_KEEP_DAYS 7)"
BACKUP_REMOTE="$(setting BACKUP_REMOTE)"
BACKUP_AGE_RECIPIENT="$(setting BACKUP_AGE_RECIPIENT)"
BACKUP_REMOTE_PRUNE="$(setting BACKUP_REMOTE_PRUNE on)"
MAX_DAYS=30

[[ "$mode" == full || "$mode" == journal ]] || { echo "Запуск: $0 [journal]"; exit 1; }
[[ "$BACKUP_KEEP_DAYS" =~ ^[0-9]+$ ]] && (( BACKUP_KEEP_DAYS >= 1 && BACKUP_KEEP_DAYS <= MAX_DAYS )) \
	|| { echo "BACKUP_KEEP_DAYS — от 1 до $MAX_DAYS: дольше копии хранить нельзя (обещание людям)"; exit 1; }
if [[ -n "$BACKUP_REMOTE" ]]; then
	[[ -n "$BACKUP_AGE_RECIPIENT" ]] \
		|| { echo "BACKUP_REMOTE задан, а BACKUP_AGE_RECIPIENT нет: незашифрованную копию с сервера не отправляем"; exit 1; }
	need rclone "apt-get install -y rclone"
	need age "apt-get install -y age"
fi

# В копии — личные данные: файлы читает только владелец (600)
umask 077
mkdir -p "$BACKUP_DIR"

# Второй запуск, пока идёт первый (cron и ручной), испортил бы файлы. Копия журнала в это время
# просто пропускается: полная копия возьмёт журнал сама
exec 9> "$BACKUP_DIR/.lock"
if ! flock -n 9; then
	[[ "$mode" == journal ]] && exit 0
	echo "$(now) копирование уже идёт, выходим"
	exit 1
fi

tmp="$(mktemp -d "$BACKUP_DIR/.tmp.XXXXXX")"
trap 'rm -rf "$tmp"' EXIT
status=0

# Зашифровать файл и положить вне сервера. $2: immutable — уже лежащий там файл не перезаписывается
send() {
	local file="$1" how="${2:-}" sealed
	sealed="$tmp/$(basename "$file").age"
	local result=0
	# Явные проверки, а не set -e: внутри функции, вызванной через «||», он не действует
	age -r "$BACKUP_AGE_RECIPIENT" -o "$sealed" "$file" \
		&& rclone copy ${how:+--immutable} "$sealed" "$BACKUP_REMOTE" || result=1
	rm -f "$sealed"
	return "$result"
}

# Журнал удалений: из тома приложения — в BACKUP_DIR и вне сервера
copy_journal() {
	local kept="$BACKUP_DIR/erasure-journal.log" fresh="$tmp/erasure-journal.log" sent="$BACKUP_DIR/.journal-sent"
	if ! read_journal > "$fresh"; then
		echo "$(now) ВНИМАНИЕ: журнал удалений не прочитан"
		return 1
	fi
	# В журнал только дописывают. Если сохранённая копия — не начало нынешнего журнала, значит том
	# с журналом пересоздан или подменён. Хорошую копию пустым журналом не затираем
	if [[ -s "$kept" ]] && ! cmp -s -n "$(stat -c %s "$kept")" "$kept" "$fresh"; then
		echo "$(now) ВНИМАНИЕ: журнал удалений в томе не продолжает сохранённую копию ($kept)."
		echo "  Похоже, том journal пересоздан. Копию не трогаю. Вернуть журнал в том: docs/DEPLOY.md, «Журнал удалений»"
		return 1
	fi
	if ! cmp -s "$fresh" "$kept" 2> /dev/null; then
		cp "$fresh" "$kept.part" && mv "$kept.part" "$kept" || return 1
	fi
	# Вне сервера — только когда журнал изменился с прошлой отправки
	if [[ -n "$BACKUP_REMOTE" && -s "$kept" ]]; then
		local sum
		sum="$(sha256sum < "$kept")"
		if [[ "$(cat "$sent" 2> /dev/null || true)" != "$sum" ]]; then
			if ! send "$kept"; then
				echo "$(now) ВНИМАНИЕ: журнал удалений не отправлен вне сервера"
				return 1
			fi
			echo "$sum" > "$sent"
			echo "$(now) журнал удалений отправлен вне сервера ($(wc -l < "$kept") строк)"
		fi
	fi
}

if [[ "$mode" == journal ]]; then
	copy_journal
	exit $?
fi

# Копии старше 30 дней — удалить в любом случае (обещание людям), даже если новая не получится
find "$BACKUP_DIR" -maxdepth 1 -type f -name '*.dump' -mmin +"$((MAX_DAYS * 1440))" -delete

stamp="$(date -u +%Y%m%dT%H%M%SZ)"
file="$BACKUP_DIR/db-$stamp.dump"
echo "$(now) копия $stamp"

# -Fc: сжатый формат pg_restore — можно восстановить и всю базу, и одну таблицу.
# Пишем во временный файл и переименовываем в конце: оборванная копия не выглядит как целая
"${compose[@]}" exec -T db pg_dump -U kismet -d kismet -Fc > "$tmp/db.dump" < /dev/null
# Проверка, что копия читается. Пустой или обрезанный файл pg_restore не разберёт
"${compose[@]}" exec -T db pg_restore --list < "$tmp/db.dump" > /dev/null
mv "$tmp/db.dump" "$file"
echo "  база: $(du -h "$file" | cut -f1)"

copy_journal || status=1

# Новая копия есть — старше BACKUP_KEEP_DAYS больше не нужны
find "$BACKUP_DIR" -maxdepth 1 -type f -name '*.dump' -mmin +"$((BACKUP_KEEP_DAYS * 1440))" -delete

if [[ -n "$BACKUP_REMOTE" ]]; then
	send "$file" immutable
	echo "  копия вне сервера: $BACKUP_REMOTE (зашифрована)"
	if [[ "$BACKUP_REMOTE_PRUNE" == on ]]; then
		rclone delete --min-age "${MAX_DAYS}d" --include 'db-*.dump.age' "$BACKUP_REMOTE"
	elif [[ -n "$(rclone lsf --files-only --min-age "$((MAX_DAYS + 1))d" --include 'db-*.dump.age' "$BACKUP_REMOTE")" ]]; then
		echo "  ВНИМАНИЕ: вне сервера лежат копии старше $MAX_DAYS дней — правило хранилища их не удаляет"
		status=1
	fi
else
	echo "  ВНИМАНИЕ: копия только на сервере (BACKUP_REMOTE не задан) — при потере сервера пропадёт и она"
fi

(( status == 0 )) && echo "$(now) готово" || echo "$(now) копия сделана, но есть предупреждения (см. выше)"
exit "$status"
