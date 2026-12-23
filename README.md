# Kismet

Сервис знакомств для брака (Кыргызстан). В ТЗ и прототипе проект называется «Насип».

Состояние: этапы 0–6 написаны и проверены тестами на вымышленных анкетах — регистрация по приглашению, анкета и тест, фото и проверка менеджером, подбор, знакомство через менеджера, жалобы и удаление данных. Настоящего сервера ещё нет. Настоящие анкеты не принимаются до ответа юриста и прохождения всех проверок из ТЗ.

- Архитектура: [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md)
- Этапы и что сделано: [docs/ROADMAP.md](docs/ROADMAP.md)
- Вопросы автору и юристу: [docs/OPEN_QUESTIONS.md](docs/OPEN_QUESTIONS.md)
- Сервер, резервные копии, обновление: [docs/DEPLOY.md](docs/DEPLOY.md)

Стек: Java 25, Spring Boot, PostgreSQL, React. Языки интерфейса: русский (основной) и киргизский.

## Запуск

Нужны Java 25, Docker и Node.js 22.

```bash
./mvnw verify            # сборка и тесты сервера (поднимает PostgreSQL в Docker)
./mvnw spring-boot:run   # сервер на http://localhost:8080, база из compose.yaml
```

При локальном запуске создаётся главный менеджер для входа в панель (`/admin`): телефон и пароль — в `src/main/resources/application-local.yaml`. Это учебные значения, на сервере они задаются в `.env`.

```bash
cd web
npm install
npm run dev              # фронт на http://localhost:5173, /api уходит на сервер
npm test
```
