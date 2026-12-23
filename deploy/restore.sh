#!/usr/bin/env bash
# Восстановление базы из копии ПОВЕРХ рабочих данных. Всё, что появилось после копии (анкеты,
# ответы, пары), будет потеряно. Использовать, только если данные пропали или испорчены.
#
#   deploy/restore.sh /var/backups/kismet/db-20270110T204000Z.dump
#   BACKUP_AGE_IDENTITY=/root/kismet-backup.key deploy/restore.sh db-….dump.age
#       зашифрованная копия из хранилища вне сервера; закрытый ключ приносит владелец
#   deploy/restore.sh db-….dump erasure-journal.log
#       новый сервер: вторым — копия журнала удалений (тоже можно .age)
#
# Журнал удалений. В копии базы есть анкеты, которые люди удалили позже. При старте приложение
# читает журнал и стирает их заново. На том же сервере журнал уже лежит в своём томе и этим
# скриптом не трогается. На новом сервере том пуст — журнал нужно передать вторым аргументом,
# иначе удалённые анкеты вернутся.
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
# shellcheck source=deploy/lib.sh
source "$ROOT/deploy/lib.sh"

dump="${1:?Укажите файл копии базы (db-….dump или db-….dump.age)}"
journal="${2:-}"
[[ -f "$dump" ]] || { echo "Файл не найден: $dump"; exit 1; }
[[ -z "$journal" || -f "$journal" ]] || { echo "Файл не найден: $journal"; exit 1; }
BACKUP_DIR="$(setting BACKUP_DIR /var/backups/kismet)"

# Расшифрованная копия — личные данные: временная папка только для владельца, в конце удаляется
umask 077
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT

if [[ "$dump" == *.age ]]; then
	decrypt "$dump" "$tmp/db.dump"
	dump="$tmp/db.dump"
fi
if [[ "$journal" == *.age ]]; then
	decrypt "$journal" "$tmp/journal.log"
	journal="$tmp/journal.log"
fi

# Копия читается? Проверяем до того, как трогать рабочую базу
"${compose[@]}" exec -T db pg_restore --list < "$dump" > /dev/null \
	|| { echo "Файл не похож на копию базы (pg_restore его не читает)"; exit 1; }

# Какой журнал удалений будет после восстановления
read_journal > "$tmp/volume.log"
install_journal=no
if [[ -n "$journal" ]]; then
	if cmp -s "$journal" "$tmp/volume.log"; then
		echo "Журнал удалений в томе совпадает с переданным."
	elif cmp -s -n "$(stat -c %s "$tmp/volume.log")" "$tmp/volume.log" "$journal"; then
		# В томе пусто или более старая часть того же журнала — берём переданный
		install_journal=yes
	elif cmp -s -n "$(stat -c %s "$journal")" "$journal" "$tmp/volume.log"; then
		echo "Журнал удалений в томе новее переданного — оставляю тот, что в томе."
	else
		echo "Журнал удалений в томе и переданный файл расходятся. Разберитесь, какой верный:"
		echo "  в томе $(wc -l < "$tmp/volume.log") строк, в файле $(wc -l < "$journal") строк."
		echo "  Заменить журнал в томе переданным: RESTORE_JOURNAL=replace $0 …"
		[[ "${RESTORE_JOURNAL:-}" == replace ]] || exit 1
		install_journal=yes
	fi
elif [[ ! -s "$tmp/volume.log" ]]; then
	echo "ВНИМАНИЕ: журнала удалений нет ни в томе, ни в аргументах."
	echo "  Если с момента этой копии кто-то удалял анкету или аккаунт, после восстановления они вернутся."
	echo "  На новом сервере передайте копию журнала вторым аргументом (docs/DEPLOY.md, «Журнал удалений»)."
fi

if [[ "${RESTORE_CONFIRM:-}" != "yes" ]]; then
	read -r -p "Рабочие данные будут заменены данными из копии. Продолжить? Введите yes: " answer
	[[ "$answer" == "yes" ]] || { echo "Отменено"; exit 1; }
fi

# Приложение останавливаем: пока идёт восстановление, оно не должно писать в базу
"${compose[@]}" stop app

# На случай, если восстановили не тот файл: нынешнее состояние базы — в отдельный файл.
# Не получилось (база испорчена) — продолжаем: ради этого и восстанавливаем
mkdir -p "$BACKUP_DIR"
before="$BACKUP_DIR/before-restore-$(date -u +%Y%m%dT%H%M%SZ).dump"
if "${compose[@]}" exec -T db pg_dump -U kismet -d kismet -Fc > "$before" < /dev/null; then
	echo "Состояние базы до восстановления сохранено: $before"
else
	rm -f "$before"
	echo "Состояние базы до восстановления сохранить не удалось — продолжаю."
fi

# Пересоздаём базу целиком: так не останется ни таблиц, ни строк, которых нет в копии
"${compose[@]}" exec -T db dropdb -U kismet --force --if-exists kismet < /dev/null
"${compose[@]}" exec -T db createdb -U kismet kismet < /dev/null
"${compose[@]}" exec -T db pg_restore -U kismet -d kismet --no-owner --no-privileges < "$dump"
# Входы, открытые на момент копии, закрываем: с тех пор человек мог выйти или сменить пароль.
# Все войдут заново
"${compose[@]}" exec -T db psql -U kismet -d kismet -q -c "truncate spring_session cascade" < /dev/null

if [[ "$install_journal" == yes ]]; then
	"${compose[@]}" run --rm --no-deps -T --entrypoint sh app -c 'cat > /app/journal/erasure.log' < "$journal"
	echo "Журнал удалений положен в том: $(wc -l < "$journal") строк."
fi

# Приложение при старте применит недостающие миграции и сотрёт заново всё, что есть в журнале удалений
started="$(date -u +%FT%TZ)"
"${compose[@]}" up -d --no-build --wait app
# Лог приложения — JSON; из строки про журнал показываем только сам текст
"${compose[@]}" logs --no-log-prefix --since "$started" app 2> /dev/null | grep -F "журналу удалений" \
	| sed -E 's/.*"message":"([^"]*)".*/\1/' | grep . \
	|| echo "По журналу удалений стирать было нечего."
echo "Восстановлено. Проверьте вход на сайт и в панель менеджера."
