package kg.kismet.moderation.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;

import kg.kismet.IntegrationTest;
import kg.kismet.MutableClock;
import kg.kismet.TestWorld;
import kg.kismet.TestWorld.Person;
import kg.kismet.matching.Matching;
import kg.kismet.shared.CurrentUser;
import kg.kismet.shared.Role;
import kg.kismet.shared.Sex;

import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.ErrorResponseException;

@IntegrationTest
class ModerationTests {

	@Autowired
	TestWorld world;

	@Autowired
	MutableClock clock;

	@Autowired
	ModerationService moderation;

	@Autowired
	Matching matching;

	@Autowired
	TransactionTemplate transactions;

	/**
	 * Пока действует ограничение, человека не предлагают никому: ни из сохранённого списка, ни вне
	 * очереди — как ответившего «интересно». Ночной пересчёт убирает его из сохранённых списков, а
	 * после конца ограничения возвращает.
	 */
	@Test
	void restrictedPersonIsOfferedToNobodyUntilRestrictionEnds() {
		var people = world.group(1, 2);
		Person man = people[0];
		Person reporter = people[1];
		Person other = people[2];
		long manId = world.profileOf(man);
		long otherId = world.profileOf(other);
		// Второй девушке он ответил «интересно»: ей его показывают вне очереди
		TestWorld.body(man.browser().post("/api/v1/candidates/" + otherId + "/interest", null));
		assertThat(TestWorld.body(other.browser().get("/api/v1/candidates"))).contains("\"number\":" + manId + ",");

		long reportId = TestWorld.number(reporter.browser().post("/api/v1/reports", "{\"profileNumber\":" + manId + ",\"reason\":\"PRESSURE\"}"), "id");
		assertThat(world.manager(Sex.FEMALE).browser().post("/api/admin/v1/reports/" + reportId + "/resolve", "{\"justified\":true}"))
			.hasStatus(HttpStatus.NO_CONTENT);

		// Список считали до ограничения — показ проверяет его заново
		assertThat(TestWorld.body(other.browser().get("/api/v1/candidates"))).doesNotContain("\"number\":" + manId + ",");
		// Ночной пересчёт: в сохранённых списках его больше нет
		matching.recomputeAll();
		assertThat(storedRows(otherId, manId)).isZero();
		assertThat(TestWorld.body(other.browser().get("/api/v1/candidates"))).doesNotContain("\"number\":" + manId + ",");

		// Ограничение кончилось: следующей ночью он возвращается
		clock.advance(Duration.ofDays(3).plusMinutes(1));
		matching.recomputeAll();
		assertThat(storedRows(otherId, manId)).isEqualTo(1);
		assertThat(TestWorld.body(other.browser().get("/api/v1/candidates"))).contains("\"number\":" + manId + ",");
	}

	private long storedRows(long owner, long candidate) {
		return jdbc.sql("select count(*) from match_scores where owner_profile_id = :owner and candidate_profile_id = :candidate")
			.param("owner", owner)
			.param("candidate", candidate)
			.query(Long.class)
			.single();
	}

	/** «Заблокированный человек исчезает»: пара закрыта, фото закрыты, друг другу их не предлагают. */
	@Test
	void blockedPersonDisappears() {
		var couple = world.couple();
		Person man = couple[0];
		Person woman = couple[1];
		long manId = world.profileOf(man);
		long womanId = world.profileOf(woman);
		long manPhoto = TestWorld.number(man.browser().get("/api/v1/profiles/" + manId + "/photos"), "id");
		world.pair(man, woman);

		assertThat(woman.browser().post("/api/v1/blocks/" + manId, null)).hasStatus(HttpStatus.NO_CONTENT);

		assertThat(woman.browser().get("/api/v1/pairs")).bodyJson().extractingPath("$[0].stage").isEqualTo("CLOSED");
		assertThat(woman.browser().get("/api/v1/photos/" + manPhoto)).hasStatus(HttpStatus.NOT_FOUND);
		assertThat(TestWorld.body(man.browser().get("/api/v1/candidates"))).doesNotContain("\"number\":" + womanId + ",");
		assertThat(TestWorld.body(man.browser().get("/api/v1/pairs"))).doesNotContain("BLOCKED");
		// Заблокировать или обжаловать незнакомую анкету нельзя: её номер не подтверждается
		var stranger = world.approved(Sex.MALE, 2);
		assertThat(stranger.browser().post("/api/v1/blocks/" + womanId, null)).hasStatus(HttpStatus.NOT_FOUND);
		assertThat(stranger.browser().post("/api/v1/reports", "{\"profileNumber\":" + womanId + ",\"reason\":\"FAKE\"}"))
			.hasStatus(HttpStatus.NOT_FOUND);
	}

	/** Давление: первая жалоба — ограничение на 3 дня, вторая — аккаунт закрыт; обжалование возвращает вход. */
	@Test
	void pressureRestrictsThenBansAndAppealRestores() {
		var first = world.couple();
		Person man = first[0];
		Person woman = first[1];
		long manId = world.profileOf(man);
		world.pair(man, woman);
		var womenManager = world.manager(Sex.FEMALE);

		var created = woman.browser().post("/api/v1/reports", "{\"profileNumber\":" + manId + ",\"reason\":\"PRESSURE\",\"text\":\"Требовал ответить сразу\"}");
		assertThat(created).hasStatus(HttpStatus.CREATED);
		long reportId = TestWorld.number(created, "id");
		assertThat(woman.browser().post("/api/v1/reports", "{\"profileNumber\":" + manId + ",\"reason\":\"PRESSURE\"}"))
			.hasStatus(HttpStatus.CONFLICT);
		// Жалобу девушки видит менеджер девушек, не менеджер парней
		var mine = "$[?(@.report.id==" + reportId + ")]";
		assertThat(world.manager(Sex.MALE).browser().get("/api/admin/v1/reports")).bodyJson().extractingPath(mine).asArray().isEmpty();
		var queue = womenManager.browser().get("/api/admin/v1/reports");
		assertThat(queue).bodyJson().extractingPath(mine + ".proposed").asArray().containsExactly("RESTRICTION");
		assertThat(queue).bodyJson().extractingPath(mine + ".overdue").asArray().containsExactly(false);

		assertThat(womenManager.browser().post("/api/admin/v1/reports/" + reportId + "/resolve", "{\"justified\":true}"))
			.hasStatus(HttpStatus.NO_CONTENT);
		assertThat(womenManager.browser().post("/api/admin/v1/reports/" + reportId + "/resolve", "{\"justified\":true}"))
			.hasStatus(HttpStatus.CONFLICT);

		// Ограничение: ему никого не предлагают, сообщение пришло
		assertThat(man.browser().get("/api/v1/candidates")).bodyJson().extractingPath("$.candidates.length()").isEqualTo(0);
		assertThat(TestWorld.body(man.browser().get("/api/v1/notifications"))).contains("penalty.restriction");
		assertThat(TestWorld.body(woman.browser().get("/api/v1/notifications"))).contains("report.resolved");
		var penalties = man.browser().get("/api/v1/penalties");
		assertThat(penalties).bodyJson().extractingPath("$[0].kind").isEqualTo("RESTRICTION");
		long penaltyId = TestWorld.number(penalties, "id");

		// Через 3 дня ограничение кончается само
		clock.advance(Duration.ofDays(3).plusMinutes(1));
		assertThat(man.browser().get("/api/v1/candidates")).bodyJson().extractingPath("$.state").isEqualTo("READY");

		// Обжаловать можно 7 дней; решает главный менеджер
		assertThat(man.browser().post("/api/v1/penalties/" + penaltyId + "/appeal", "{\"text\":\"Я не давил\"}"))
			.hasStatus(HttpStatus.NO_CONTENT);
		assertThat(womenManager.browser().post("/api/admin/v1/penalties/" + penaltyId + "/decision", "{\"cancel\":true}"))
			.hasStatus(HttpStatus.FORBIDDEN);
		assertThat(world.chief().browser().post("/api/admin/v1/penalties/" + penaltyId + "/decision", "{\"cancel\":false}"))
			.hasStatus(HttpStatus.NO_CONTENT);
		assertThat(TestWorld.body(man.browser().get("/api/v1/notifications"))).contains("appeal.upheld");
	}

	@Test
	void moneyRequestBansAtOnceAndCancelledBanRestoresLogin() {
		var couple = world.couple();
		Person man = couple[0];
		Person woman = couple[1];
		long pairId = world.pair(man, woman);
		long reportId = TestWorld.number(
				man.browser().post("/api/v1/reports", "{\"profileNumber\":" + world.profileOf(woman) + ",\"reason\":\"MONEY\"}"), "id");

		assertThat(world.manager(Sex.MALE).browser().post("/api/admin/v1/reports/" + reportId + "/resolve", "{\"justified\":true}"))
			.hasStatus(HttpStatus.NO_CONTENT);

		// Аккаунт закрыт: вход прекращён, войти заново нельзя
		assertThat(woman.browser().get("/api/v1/pairs")).hasStatus(HttpStatus.UNAUTHORIZED);
		var login = TestWorld.loginJson(woman.email(), TestWorld.PASSWORD);
		assertThat(world.browser().post("/api/v1/auth/login", login)).hasStatus(HttpStatus.UNAUTHORIZED);
		assertThat(pairId).isPositive();

		// Обжалование по телефону записывает менеджер, решает главный
		long penaltyId = penaltyOf(reportId);
		// …и только менеджер, который ведёт анкеты этого пола: чужая мера для него «не существует»
		assertThat(world.manager(Sex.MALE).browser().post("/api/admin/v1/penalties/" + penaltyId + "/appeal", "{\"text\":\"Это ошибка\"}"))
			.hasStatus(HttpStatus.NOT_FOUND)
			.bodyJson()
			.extractingPath("$.code")
			.isEqualTo("penalty.not_found");
		var womenManager = world.manager(Sex.FEMALE);
		assertThat(womenManager.browser().post("/api/admin/v1/penalties/" + penaltyId + "/appeal", "{\"text\":\"Это ошибка\"}"))
			.hasStatus(HttpStatus.NO_CONTENT);
		// Обжалование одно: второй раз его не записать и не переписать
		assertThat(womenManager.browser().post("/api/admin/v1/penalties/" + penaltyId + "/appeal", "{\"text\":\"Другой текст\"}"))
			.hasStatus(HttpStatus.CONFLICT)
			.bodyJson()
			.extractingPath("$.code")
			.isEqualTo("appeal.not_possible");
		assertThat(world.chief().browser().get("/api/admin/v1/appeals")).bodyJson()
			.extractingPath("$[?(@.id==" + penaltyId + ")].kind")
			.asArray()
			.containsExactly("BAN");
		assertThat(world.chief().browser().post("/api/admin/v1/penalties/" + penaltyId + "/decision", "{\"cancel\":true}"))
			.hasStatus(HttpStatus.NO_CONTENT);

		assertThat(world.browser().post("/api/v1/auth/login", login)).hasStatusOk();
		// Решение окончательное: второй раз — тем более в другую сторону — его не принять
		assertThat(world.chief().browser().post("/api/admin/v1/penalties/" + penaltyId + "/decision", "{\"cancel\":false}"))
			.hasStatus(HttpStatus.CONFLICT)
			.bodyJson()
			.extractingPath("$.code")
			.isEqualTo("appeal.not_possible");
		assertThat(world.browser().post("/api/v1/auth/login", login)).hasStatusOk();
		assertThat(world.chief().browser().post("/api/admin/v1/penalties/999999999/decision", "{\"cancel\":true}"))
			.hasStatus(HttpStatus.NOT_FOUND)
			.bodyJson()
			.extractingPath("$.code")
			.isEqualTo("penalty.not_found");
	}

	/**
	 * Человек обжаловал меру и удалил анкету. Текст обжалования главному менеджеру ещё нужен, чтобы
	 * решить; как только решение принято, текст стирается: анкеты уже нет, хранить его незачем.
	 */
	@Test
	void pendingAppealOutlivesProfileOnlyUntilItIsDecided() {
		var people = world.group(1, 1);
		Person man = people[0];
		long penaltyId = penaltyFor(people[1], world.profileOf(man), "OTHER", world.manager(Sex.FEMALE));
		assertThat(man.browser().post("/api/v1/penalties/" + penaltyId + "/appeal", "{\"text\":\"Я ничего такого не писал\"}"))
			.hasStatus(HttpStatus.NO_CONTENT);

		assertThat(man.browser().delete("/api/v1/profiles/" + world.profileOf(man))).hasStatus(HttpStatus.NO_CONTENT);

		assertThat(appealText(penaltyId)).isEqualTo("Я ничего такого не писал");
		assertThat(world.chief().browser().post("/api/admin/v1/penalties/" + penaltyId + "/decision", "{\"cancel\":false}"))
			.hasStatus(HttpStatus.NO_CONTENT);
		assertThat(appealText(penaltyId)).isNull();
		assertThat(jdbc.sql("select appeal_status from penalties where id = :id").param("id", penaltyId).query(String.class).single())
			.isEqualTo("UPHELD");
	}

	private String appealText(long penaltyId) {
		return jdbc.sql("select appeal_text from penalties where id = :id").param("id", penaltyId).query(String.class).optional().orElse(null);
	}

	/**
	 * Два закрытия аккаунта по двум жалобам. Отмена одного не открывает вход: второе ещё действует.
	 */
	@Test
	void cancellingOneOfTwoBansKeepsAccountClosed() {
		var people = world.group(2, 1);
		Person woman = people[2];
		long womanId = world.profileOf(woman);
		await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> assertThat(TestWorld.body(people[1].browser().get("/api/v1/candidates")))
			.contains("\"number\":" + womanId + ","));
		var report = "{\"profileNumber\":" + womanId + ",\"reason\":\"FAKE\"}";
		long first = TestWorld.number(people[0].browser().post("/api/v1/reports", report), "id");
		long second = TestWorld.number(people[1].browser().post("/api/v1/reports", report), "id");
		var chief = world.chief();
		for (long id : new long[] { first, second }) {
			assertThat(chief.browser().post("/api/admin/v1/reports/" + id + "/resolve", "{\"justified\":true}"))
				.hasStatus(HttpStatus.NO_CONTENT);
		}
		var login = TestWorld.loginJson(woman.email(), TestWorld.PASSWORD);
		assertThat(world.browser().post("/api/v1/auth/login", login)).hasStatus(HttpStatus.UNAUTHORIZED);

		cancel(chief, penaltyOf(first));
		assertThat(world.browser().post("/api/v1/auth/login", login)).hasStatus(HttpStatus.UNAUTHORIZED);

		cancel(chief, penaltyOf(second));
		assertThat(world.browser().post("/api/v1/auth/login", login)).hasStatusOk();
	}

	private void cancel(Person chief, long penaltyId) {
		assertThat(chief.browser().post("/api/admin/v1/penalties/" + penaltyId + "/appeal", "{\"text\":\"Это ошибка\"}"))
			.hasStatus(HttpStatus.NO_CONTENT);
		assertThat(chief.browser().post("/api/admin/v1/penalties/" + penaltyId + "/decision", "{\"cancel\":true}"))
			.hasStatus(HttpStatus.NO_CONTENT);
	}

	/**
	 * Блокировка и меры записаны на человека, а не на номер анкеты: новая анкета их не снимает,
	 * и следующая мера за то же — строже.
	 */
	@Test
	void blockAndPenaltiesFollowAccountNotProfileNumber() {
		var people = world.group(1, 2);
		Person man = people[0];
		Person blocker = people[1];
		Person other = people[2];
		long oldId = world.profileOf(man);
		await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> assertThat(TestWorld.body(blocker.browser().get("/api/v1/candidates")))
			.contains("\"number\":" + oldId + ","));
		long firstReport = TestWorld.number(
				blocker.browser().post("/api/v1/reports", "{\"profileNumber\":" + oldId + ",\"reason\":\"CONTACT\",\"text\":\"В рассказе о себе телефон\"}"),
				"id");
		var womenManager = world.manager(Sex.FEMALE);
		assertThat(womenManager.browser().post("/api/admin/v1/reports/" + firstReport + "/resolve", "{\"justified\":true}"))
			.hasStatus(HttpStatus.NO_CONTENT);
		assertThat(man.browser().get("/api/v1/penalties")).bodyJson().extractingPath("$[0].kind").isEqualTo("WARNING");

		long freshId = world.recreateProfile(man);
		matching.recomputeAll();

		// Жалоба заодно блокирует: друг другу их не предлагают и с новой анкетой
		assertThat(TestWorld.body(blocker.browser().get("/api/v1/candidates"))).doesNotContain("\"number\":" + freshId + ",");
		assertThat(TestWorld.body(man.browser().get("/api/v1/candidates"))).contains("\"number\":" + world.profileOf(other) + ",")
			.doesNotContain("\"number\":" + world.profileOf(blocker) + ",");

		// Вторая жалоба за то же — уже на новую анкету: менеджер видит прежнюю меру, следующая — ограничение
		long secondReport = TestWorld.number(
				other.browser().post("/api/v1/reports", "{\"profileNumber\":" + freshId + ",\"reason\":\"CONTACT\"}"), "id");
		var mine = "$[?(@.report.id==" + secondReport + ")]";
		var queue = womenManager.browser().get("/api/admin/v1/reports");
		assertThat(queue).bodyJson().extractingPath(mine + ".proposed").asArray().containsExactly("RESTRICTION");
		assertThat(queue).bodyJson().extractingPath(mine + ".earlier[0].kind").asArray().containsExactly("WARNING");
		// Менеджеру не нужны ни номера аккаунтов, ни текст чужого обжалования
		assertThat(TestWorld.body(queue)).doesNotContain("appealText").doesNotContain("userId").doesNotContain("UserId");
		assertThat(womenManager.browser().post("/api/admin/v1/reports/" + secondReport + "/resolve", "{\"justified\":true}"))
			.hasStatus(HttpStatus.NO_CONTENT);
		assertThat(man.browser().get("/api/v1/penalties")).bodyJson().extractingPath("$[0].kind").isEqualTo("RESTRICTION");
		assertThat(TestWorld.body(man.browser().get("/api/v1/penalties"))).doesNotContain("userId");
	}

	/** Обжаловать меру можно один раз и только в течение семи дней. */
	@Test
	void appealIsPossibleOnceAndOnlyWithinSevenDays() {
		var people = world.group(1, 2);
		Person man = people[0];
		long manId = world.profileOf(man);
		var womenManager = world.manager(Sex.FEMALE);
		long first = penaltyFor(people[1], manId, "CONTACT", womenManager);
		// Обе меры — предупреждения: вход остаётся открытым, обжалует сам человек
		long second = penaltyFor(people[2], manId, "OTHER", womenManager);

		assertThat(man.browser().post("/api/v1/penalties/" + first + "/appeal", "{\"text\":\"Телефона там не было\"}"))
			.hasStatus(HttpStatus.NO_CONTENT);
		assertThat(man.browser().post("/api/v1/penalties/" + first + "/appeal", "{\"text\":\"И ещё раз\"}"))
			.hasStatus(HttpStatus.CONFLICT)
			.bodyJson()
			.extractingPath("$.code")
			.isEqualTo("appeal.not_possible");

		clock.advance(ModerationService.APPEAL_PERIOD.plusMinutes(1));
		assertThat(man.browser().post("/api/v1/penalties/" + second + "/appeal", "{\"text\":\"Поздно спохватился\"}"))
			.hasStatus(HttpStatus.CONFLICT)
			.bodyJson()
			.extractingPath("$.code")
			.isEqualTo("appeal.not_possible");
	}

	/** Жалоба от {@code reporter} признана верной; возвращает номер меры, которую получил владелец анкеты. */
	private long penaltyFor(Person reporter, long targetProfileId, String reason, Person manager) {
		long reportId = TestWorld.number(
				reporter.browser().post("/api/v1/reports", "{\"profileNumber\":" + targetProfileId + ",\"reason\":\"" + reason + "\"}"), "id");
		assertThat(manager.browser().post("/api/admin/v1/reports/" + reportId + "/resolve", "{\"justified\":true}"))
			.hasStatus(HttpStatus.NO_CONTENT);
		return penaltyOf(reportId);
	}

	/** Жаловавшаяся удалила анкету и завела новую: её открытую жалобу по-прежнему видит менеджер девушек, и только он. */
	@Test
	void openReportStaysWithManagerOfReporterSexAfterReporterRecreatesProfile() {
		var couple = world.couple();
		Person man = couple[0];
		Person woman = couple[1];
		long reportId = TestWorld.number(
				woman.browser().post("/api/v1/reports", "{\"profileNumber\":" + world.profileOf(man) + ",\"reason\":\"FAKE\"}"), "id");

		world.recreateProfile(woman);

		var mine = "$[?(@.report.id==" + reportId + ")]";
		assertThat(world.manager(Sex.FEMALE).browser().get("/api/admin/v1/reports")).hasStatusOk().bodyJson().extractingPath(mine).asArray().hasSize(1);
		assertThat(world.manager(Sex.MALE).browser().get("/api/admin/v1/reports")).hasStatusOk().bodyJson().extractingPath(mine).asArray().isEmpty();
	}

	/** Два нажатия «пожаловаться» в одну секунду дают одну жалобу, а не две и не ошибку сервера. */
	@Test
	void twoReportsAtTheSameMomentMakeOne() throws Exception {
		var couple = world.couple();
		var woman = new CurrentUser(couple[1].userId(), Role.PARTICIPANT, null);
		long manId = world.profileOf(couple[0]);
		var pool = Executors.newFixedThreadPool(2);
		var start = new CountDownLatch(1);
		Callable<String> press = () -> {
			start.await();
			try {
				moderation.report(woman, manId, Ladder.Reason.OTHER, "Грубил");
				return "created";
			}
			catch (ErrorResponseException e) {
				return String.valueOf(e.getBody().getProperties().get("code"));
			}
		};
		try {
			var one = pool.submit(press);
			var two = pool.submit(press);
			start.countDown();
			assertThat(List.of(one.get(15, TimeUnit.SECONDS), two.get(15, TimeUnit.SECONDS)))
				.containsExactlyInAnyOrder("created", "report.exists");
		}
		finally {
			pool.shutdownNow();
		}
		assertThat(jdbc.sql("select count(*) from reports where reporter_user_id = :user").param("user", couple[1].userId()).query(Integer.class).single())
			.isEqualTo(1);
	}

	/**
	 * Две жалобы на одного человека решаются одновременно. Второе решение ждёт первое и видит его
	 * меру: получается предупреждение и ограничение, а не два предупреждения.
	 */
	@Test
	void twoDecisionsAboutOnePersonClimbTheLadderInTurn() throws Exception {
		var people = world.group(2, 1);
		Person woman = people[2];
		long womanId = world.profileOf(woman);
		await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> assertThat(TestWorld.body(people[1].browser().get("/api/v1/candidates")))
			.contains("\"number\":" + womanId + ","));
		var report = "{\"profileNumber\":" + womanId + ",\"reason\":\"OTHER\"}";
		long first = TestWorld.number(people[0].browser().post("/api/v1/reports", report), "id");
		long second = TestWorld.number(people[1].browser().post("/api/v1/reports", report), "id");
		var chief = new CurrentUser(world.chief().userId(), Role.CHIEF_MANAGER, null);
		var other = Executors.newSingleThreadExecutor();
		try {
			Future<?> waiting = transactions.execute(status -> {
				moderation.resolve(chief, first, true, null);
				var decision = other.submit(() -> moderation.resolve(chief, second, true, null));
				assertThatThrownBy(() -> decision.get(700, TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);
				return decision;
			});
			waiting.get(15, TimeUnit.SECONDS);
		}
		finally {
			other.shutdownNow();
		}
		assertThat(jdbc.sql("select kind from penalties where user_id = :user order by id").param("user", woman.userId()).query(String.class).list())
			.containsExactly("WARNING", "RESTRICTION");
	}

	/**
	 * Удаление анкеты стирает свободный текст: что человек писал сам и что писали о нём.
	 * Сама мера (без текста) остаётся за аккаунтом.
	 */
	@Test
	void deletingProfileErasesTextsWrittenByAndAboutPerson() {
		var couple = world.couple();
		Person man = couple[0];
		Person woman = couple[1];
		long manId = world.profileOf(man);
		world.pair(man, woman);
		long resolved = TestWorld.number(
				woman.browser().post("/api/v1/reports", "{\"profileNumber\":" + manId + ",\"reason\":\"OTHER\",\"text\":\"Грубо разговаривал\"}"), "id");
		assertThat(world.chief().browser().post("/api/admin/v1/reports/" + resolved + "/resolve", "{\"justified\":true,\"note\":\"Подтвердил по телефону\"}"))
			.hasStatus(HttpStatus.NO_CONTENT);
		long penaltyId = penaltyOf(resolved);
		assertThat(man.browser().post("/api/v1/penalties/" + penaltyId + "/appeal", "{\"text\":\"Я был вежлив\"}"))
			.hasStatus(HttpStatus.NO_CONTENT);
		assertThat(world.chief().browser().post("/api/admin/v1/penalties/" + penaltyId + "/decision", "{\"cancel\":false}"))
			.hasStatus(HttpStatus.NO_CONTENT);

		assertThat(man.browser().delete("/api/v1/profiles/" + manId)).hasStatus(HttpStatus.NO_CONTENT);

		assertThat(jdbc.sql("select count(*) from reports where id = :id and text is null and note is null").param("id", resolved).query(Integer.class).single())
			.isEqualTo(1);
		assertThat(jdbc.sql("select count(*) from penalties where id = :id and appeal_text is null and kind = 'WARNING'").param("id", penaltyId).query(Integer.class).single())
			.isEqualTo(1);
	}

	/** Открытую жалобу на уже удалённую анкету менеджер ещё читает; после решения текст стирается. */
	@Test
	void openReportAboutDeletedProfileLosesTextWhenResolved() {
		var couple = world.couple();
		Person man = couple[0];
		long manId = world.profileOf(man);
		long open = TestWorld.number(
				couple[1].browser().post("/api/v1/reports", "{\"profileNumber\":" + manId + ",\"reason\":\"OTHER\",\"text\":\"Грубо разговаривал\"}"), "id");

		assertThat(man.browser().delete("/api/v1/profiles/" + manId)).hasStatus(HttpStatus.NO_CONTENT);

		var mine = "$[?(@.report.id==" + open + ")]";
		assertThat(world.chief().browser().get("/api/admin/v1/reports")).bodyJson().extractingPath(mine + ".report.text").asArray().containsExactly("Грубо разговаривал");
		assertThat(world.chief().browser().post("/api/admin/v1/reports/" + open + "/resolve", "{\"justified\":true,\"note\":\"Подтвердилось\"}"))
			.hasStatus(HttpStatus.NO_CONTENT);
		assertThat(jdbc.sql("select count(*) from reports where id = :id and text is null and note is null and justified").param("id", open).query(Integer.class).single())
			.isEqualTo(1);
		// Мера всё равно записана на человека
		assertThat(man.browser().get("/api/v1/penalties")).bodyJson().extractingPath("$[0].kind").isEqualTo("WARNING");
	}

	@Test
	void unjustifiedReportLeavesNoPenalty() {
		var couple = world.couple();
		world.pair(couple[0], couple[1]);
		long reportId = TestWorld.number(couple[1].browser()
			.post("/api/v1/reports", "{\"profileNumber\":" + world.profileOf(couple[0]) + ",\"reason\":\"FAKE\"}"), "id");

		assertThat(world.chief().browser().post("/api/admin/v1/reports/" + reportId + "/resolve", "{\"justified\":false,\"note\":\"не подтвердилось\"}"))
			.hasStatus(HttpStatus.NO_CONTENT);

		assertThat(TestWorld.body(couple[0].browser().get("/api/v1/penalties"))).isEqualTo("[]");
		assertThat(couple[0].browser().get("/api/v1/candidates")).bodyJson().extractingPath("$.state").isEqualTo("READY");
	}

	/** Жалобу решает менеджер того, кто жаловался. Менеджеру другого пола она не видна ни в списке, ни по номеру. */
	@Test
	void reportIsHiddenFromManagerOfOtherSexEvenByNumber() {
		var couple = world.couple();
		world.pair(couple[0], couple[1]);
		long reportId = TestWorld.number(couple[0].browser()
			.post("/api/v1/reports", "{\"profileNumber\":" + world.profileOf(couple[1]) + ",\"reason\":\"FAKE\"}"), "id");
		var womenManager = world.manager(Sex.FEMALE);
		var mine = "$[?(@.report.id==" + reportId + ")]";

		assertThat(womenManager.browser().post("/api/admin/v1/reports/" + reportId + "/resolve", "{\"justified\":true}"))
			.hasStatus(HttpStatus.NOT_FOUND)
			.bodyJson()
			.extractingPath("$.code")
			.isEqualTo("report.not_found");

		assertThat(womenManager.browser().get("/api/admin/v1/reports")).hasStatusOk().bodyJson().extractingPath(mine).asArray().isEmpty();
		assertThat(world.manager(Sex.MALE).browser().get("/api/admin/v1/reports")).hasStatusOk().bodyJson().extractingPath(mine).asArray().hasSize(1);
		assertThat(jdbc.sql("select status from reports where id = :id").param("id", reportId).query(String.class).single())
			.isEqualTo("OPEN");
	}

	@Test
	void metricsAreNumbersOnly() {
		world.approved(Sex.FEMALE, 2);

		var metrics = world.manager(Sex.FEMALE).browser().get("/api/admin/v1/metrics");

		assertThat(metrics).hasStatusOk().bodyJson().extractingPath("$.approvedWomen").asNumber().isNotNull();
		assertThat(TestWorld.body(metrics)).contains("\"profiles\":", "\"introduced\":", "\"reportsOverdue\":", "\"reviewsOverdue\":",
			"\"gateNeeded\":");
		assertThat(world.participant().browser().get("/api/admin/v1/metrics")).hasStatus(HttpStatus.FORBIDDEN);
	}

	/**
	 * «Просрочено» в показателях считается по часам приложения — тем же, по которым менеджер видит сроки
	 * в своих списках. Тест переводит именно их; часы базы стоят на месте.
	 */
	@Test
	void overdueMetricsFollowApplicationClock() {
		// просьба о помощи менеджера — срок 24 часа
		var asking = world.couple();
		long askingPair = world.pair(asking[0], asking[1]);
		asking[1].browser().post("/api/v1/pairs/" + askingPair + "/help", null);
		// жалоба — срок 24 часа (пара при жалобе закрывается, поэтому для просьбы выше — другая пара)
		var couple = world.couple();
		world.pair(couple[0], couple[1]);
		couple[1].browser().post("/api/v1/reports", "{\"profileNumber\":" + world.profileOf(couple[0]) + ",\"reason\":\"FAKE\"}");
		// проверка анкеты — срок 24 часа
		world.submitted(Sex.FEMALE, 2);
		var before = world.chief().browser().get("/api/admin/v1/metrics");

		clock.advance(Duration.ofDays(3).plusMinutes(1));

		var after = world.chief().browser().get("/api/admin/v1/metrics");
		for (var metric : List.of("helpOverdue", "reportsOverdue", "reviewsOverdue")) {
			assertThat(TestWorld.number(after, metric)).as(metric).isGreaterThan(TestWorld.number(before, metric));
		}
	}

	@Autowired
	JdbcClient jdbc;

	private long penaltyOf(long reportId) {
		return jdbc.sql("select id from penalties where report_id = :id").param("id", reportId).query(Long.class).single();
	}

}
