# Образ приложения (сервер на Java). Сайт на React собирается отдельно — deploy/nginx/Dockerfile.
#
# Два этапа: в первом JDK и Maven собирают jar, во второй попадает только JRE и результат.
# В итоговом образе нет компилятора, Maven и исходников: он меньше, и в нём меньше того,
# что можно атаковать.
#
# Тесты здесь не запускаются (-DskipTests): им нужен Docker (Testcontainers), а внутри сборки
# образа его нет. Тесты гоняются до сборки: ./mvnw verify.

FROM eclipse-temurin:25-jdk AS build
WORKDIR /src
# Сначала только то, от чего зависят библиотеки: пока pom.xml не менялся, Docker берёт этот
# слой из кэша и библиотеки заново не качает
COPY mvnw pom.xml ./
COPY .mvn .mvn
# sed: если проект склонирован на Windows с CRLF, mvnw иначе не запустится
RUN sed -i "s/\r$//" mvnw && chmod +x mvnw
RUN --mount=type=cache,target=/root/.m2 ./mvnw -B -q dependency:go-offline
COPY src src
# extract --layers: jar раскладывается на части по частоте изменений (библиотеки отдельно от нашего кода)
RUN --mount=type=cache,target=/root/.m2 ./mvnw -B -q -DskipTests package \
    && java -Djarmode=tools -jar target/kismet-*.jar extract --layers --launcher --destination /extracted

FROM eclipse-temurin:25-jre
WORKDIR /app
# Не root: если в приложении найдут дыру, у взломщика не будет прав root в контейнере.
# /app/journal — журнал удалений (том journal в compose.prod.yaml): новый том берёт владельца этой папки
RUN groupadd --system kismet && useradd --system --gid kismet --no-create-home kismet \
    && mkdir -p /app/journal && chown kismet:kismet /app/journal
# Номер смотрящего поверх фото рисует Java (AWT), ей нужен хотя бы один шрифт. В базовом образе
# он есть (DejaVu, с кириллицей). Проверяем при сборке: пропадёт шрифт — упадёт сборка, а не показ фото
RUN fc-list : family | grep -q . || { echo "В образе нет шрифтов: номер на фото не нарисовать"; exit 1; }
# Слои от редко меняющихся к часто меняющимся: при правке нашего кода обновится только
# последний слой (сотни КБ), а не все библиотеки (десятки МБ)
COPY --from=build /extracted/dependencies/ ./
COPY --from=build /extracted/spring-boot-loader/ ./
COPY --from=build /extracted/snapshot-dependencies/ ./
COPY --from=build /extracted/application/ ./
USER kismet
EXPOSE 8080
# UTF-8 явно: без локали Java читает переменные окружения как ASCII, и кириллица превращается в «????»
ENV LANG=C.UTF-8
# MaxRAMPercentage: куча — 65% от лимита памяти контейнера, а не от памяти всего сервера. Остальное —
# память вне кучи: классы, стеки потоков, буферы, обработка фото. ExitOnOutOfMemoryError: при нехватке
# памяти процесс завершается, и Docker перезапускает его, а не оставляет полуживым
ENV JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=65 -XX:+ExitOnOutOfMemoryError"
# java — процесс 1: получает SIGTERM от docker stop и успевает дописать начатые запросы
ENTRYPOINT ["java", "org.springframework.boot.loader.launch.JarLauncher"]
