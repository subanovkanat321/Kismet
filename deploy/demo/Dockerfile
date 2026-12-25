# Сайт для демонстрации (compose.demo.yaml): обычный HTTP, без сертификата. На сервере — deploy/nginx/Dockerfile.
FROM node:22-slim AS web
WORKDIR /web
COPY web/package.json web/package-lock.json ./
RUN --mount=type=cache,target=/root/.npm npm ci --no-audit --no-fund
COPY web/ ./
COPY src/main/resources/brand.yaml /src/main/resources/brand.yaml
RUN npm run build

FROM nginx:1.28
COPY deploy/demo/nginx.conf /etc/nginx/conf.d/default.conf
COPY --from=web /web/dist/ /usr/share/nginx/html/
