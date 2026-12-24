# nginx перед приложением: HTTPS, сам сайт (React), ограничение частоты запросов, заголовки безопасности.
# Собирается из корня проекта (compose.prod.yaml: context — корень, dockerfile — этот файл),
# потому что нужны и web/, и deploy/nginx/.
#
# Два этапа: в первом Node собирает сайт в набор статических файлов (web/dist), во второй попадают
# только эти файлы и настройки nginx. Node и исходники сайта в итоговый образ не попадают.
# Сертификат Let's Encrypt получает соседний контейнер certbot.

FROM node:22-slim AS web
WORKDIR /web
# Сначала только список библиотек: пока он не менялся, слой с node_modules берётся из кэша
COPY web/package.json web/package-lock.json ./
# npm ci ставит ровно те версии, что записаны в package-lock.json
RUN --mount=type=cache,target=/root/.npm npm ci --no-audit --no-fund
COPY web/ ./
# Название сервиса сайт берёт из того же файла, что и сервер
COPY src/main/resources/brand.yaml /src/main/resources/brand.yaml
# Проверка типов и сборка. Тесты сайта гоняются до сборки образа: npm test
RUN npm run build

# Вариант на Debian, не alpine: в нём уже есть openssl (нужен для временного сертификата при первом
# запуске), и при сборке ничего не надо доустанавливать из сети
FROM nginx:1.28
RUN rm -rf /usr/share/nginx/html/*
COPY deploy/nginx/templates/ /etc/nginx/templates/
COPY deploy/nginx/snippets/ /etc/nginx/snippets/
COPY --chmod=755 deploy/nginx/40-certificate.sh /docker-entrypoint.d/
COPY --from=web /web/dist/ /usr/share/nginx/html/
