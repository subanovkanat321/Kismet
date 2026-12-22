# Kismet

Сервис знакомств для брака (Кыргызстан). В ТЗ и прототипе проект называется «Насип».

Состояние: этап 0, каркас без функций. Настоящие анкеты не принимаются до ответа юриста и прохождения всех проверок из ТЗ.

- Архитектура: [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md)
- Этапы и что сделано: [docs/ROADMAP.md](docs/ROADMAP.md)
- Вопросы автору и юристу: [docs/OPEN_QUESTIONS.md](docs/OPEN_QUESTIONS.md)

Стек: Java 25, Spring Boot, PostgreSQL, React. Языки интерфейса: русский (основной) и киргизский.

## Запуск

Нужны Java 25, Docker и Node.js 22.

```bash
./mvnw verify            # сборка и тесты сервера (поднимает PostgreSQL в Docker)
./mvnw spring-boot:run   # сервер на http://localhost:8080, база из compose.yaml
```

```bash
cd web
npm install
npm run dev              # фронт на http://localhost:5173, /api уходит на сервер
npm test
```
