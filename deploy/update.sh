#!/usr/bin/env bash
# Первый запуск и обновление сайта:
#   bash /opt/kismet/deploy/update.sh
#
# Что делает:
#   1. копия базы (если сайт уже работает);
#   2. новая версия: git pull и сборка образов приложения и nginx под меткой «next».
#      Работающая версия («current») при этом не трогается;
#   3. замена: current → previous (для отката), next → current, перезапуск контейнеров
#      и ожидание ответа «готово» от приложения;
#   4. не поднялась новая версия — сам возвращает прежнюю.
# Пока приложение перезапускается (около минуты), сайт открывается, а на действия отвечает
# «Сайт обновляется». Вернуть прежнюю версию вручную: bash deploy/rollback.sh
#
# Почему метки, а не номера образов. У образа без метки в новых версиях Docker нет имени, и
# вернуться к нему нельзя. Поэтому у каждой нужной версии всегда есть метка:
#   current — работает сейчас, previous — работала до обновления, next — собрана и ждёт замены,
#   failed — не поднялась (оставлена, чтобы посмотреть, что в ней не так).
#
# KISMET_PREBUILT=1 — образы kismet-app:next и kismet-nginx:next уже собраны в другом месте
# и загружены (docker load): git не трогать и ничего не собирать.
#
# Миграции базы новая версия применяет при старте. Откат версии базу не откатывает, поэтому
# миграции только добавляют (таблицы, колонки); удаление старого — отдельным обновлением позже.
# Исключение — V21: после неё к прежней версии возвращает только восстановление из копии (docs/DEPLOY.md).
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
cd "$ROOT"
# shellcheck source=deploy/lib.sh
source "$ROOT/deploy/lib.sh"
[[ -f "$ROOT/.env" ]] || { echo "Нет файла $ROOT/.env — создайте его по образцу .env.example (docs/DEPLOY.md)"; exit 1; }

exec 8> /tmp/kismet-deploy.lock
flock -n 8 || { echo "Обновление или откат уже идёт"; exit 1; }

image_id() { docker image inspect --format '{{.Id}}' "$1" 2> /dev/null || true; }
start() { "${compose[@]}" up -d --no-build --remove-orphans --wait --wait-timeout 300; }

say "1/3 Копия базы перед обновлением"
if app_running; then
	"$ROOT/deploy/backup.sh"
else
	echo "Сайт ещё не запущен — копировать нечего."
fi

say "2/3 Новая версия"
if [[ "${KISMET_PREBUILT:-}" == 1 ]]; then
	echo "Образы уже готовы (KISMET_PREBUILT=1) — не собираю."
else
	if git -C "$ROOT" rev-parse --git-dir > /dev/null 2>&1; then
		git -C "$ROOT" pull --ff-only
	fi
	# APP_TAG подставляется в имя образа в compose.prod.yaml: собираем kismet-app:next и kismet-nginx:next
	APP_TAG=next "${compose[@]}" build app nginx
fi
next_app="$(image_id kismet-app:next)"
next_nginx="$(image_id kismet-nginx:next)"
[[ -n "$next_app" && -n "$next_nginx" ]] || { echo "Нет образов kismet-app:next и kismet-nginx:next"; exit 1; }

# Сайт и приложение меняются и откатываются вместе: они должны быть одной версии
changed=no
had_current=no
if [[ -n "$(image_id kismet-app:current)" && -n "$(image_id kismet-nginx:current)" ]]; then
	had_current=yes
	if [[ "$(image_id kismet-app:current)" != "$next_app" || "$(image_id kismet-nginx:current)" != "$next_nginx" ]]; then
		changed=yes
		# Прежняя точка отката на время попытки живёт под меткой older: не поднимется новая
		# версия — вернём её на место
		docker tag kismet-app:previous kismet-app:older 2> /dev/null || true
		docker tag kismet-nginx:previous kismet-nginx:older 2> /dev/null || true
		docker tag kismet-app:current kismet-app:previous
		docker tag kismet-nginx:current kismet-nginx:previous
		echo "Работающая версия сохранена для отката (previous)."
	else
		echo "Эта версия уже работает."
	fi
fi
docker tag kismet-app:next kismet-app:current
docker tag kismet-nginx:next kismet-nginx:current

say "3/3 Запуск"
if start; then
	# next и older больше не нужны: новая версия теперь current, прежняя — previous.
	# docker rmi по метке снимает только метку; сам образ удаляется, когда меток не осталось
	docker rmi kismet-app:next kismet-nginx:next kismet-app:older kismet-nginx:older > /dev/null 2>&1 || true
	"${compose[@]}" ps
	echo
	echo "Готово. Если что-то не так — вернуть прежнюю версию: bash $ROOT/deploy/rollback.sh"
	exit 0
fi

echo
echo "Новая версия не поднялась. Конец лога приложения:"
"${compose[@]}" logs --no-log-prefix --tail 30 app 2>&1 | cut -c1-600 || true
if [[ "$changed" == yes ]]; then
	say "Возвращаю прежнюю версию"
	docker tag kismet-app:next kismet-app:failed
	docker tag kismet-nginx:next kismet-nginx:failed
	docker tag kismet-app:previous kismet-app:current
	docker tag kismet-nginx:previous kismet-nginx:current
	# Точка отката — та же, что была до попытки
	docker tag kismet-app:older kismet-app:previous 2> /dev/null || true
	docker tag kismet-nginx:older kismet-nginx:previous 2> /dev/null || true
	docker rmi kismet-app:next kismet-nginx:next kismet-app:older kismet-nginx:older > /dev/null 2>&1 || true
	if start; then
		echo "Сайт снова работает на прежней версии. Новая не установлена (образы: kismet-app:failed, kismet-nginx:failed)."
	else
		echo "Прежняя версия тоже не поднялась. Смотрите: docker compose -f compose.prod.yaml --env-file .env logs app"
	fi
elif [[ "$had_current" == no ]]; then
	echo "Это первый запуск — возвращаться не к чему. Исправьте причину и запустите скрипт ещё раз."
fi
exit 1
