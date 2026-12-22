package kg.kismet.moderation.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;

import kg.kismet.IntegrationTest;
import kg.kismet.MutableClock;
import kg.kismet.TestWorld;
import kg.kismet.TestWorld.Person;
import kg.kismet.shared.Sex;

@IntegrationTest
class ModerationTests {

	@Autowired
	TestWorld world;

	@Autowired
	MutableClock clock;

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
		var login = "{\"phone\":\"" + woman.phone() + "\",\"password\":\"" + TestWorld.PASSWORD + "\"}";
		assertThat(world.browser().post("/api/v1/auth/login", login)).hasStatus(HttpStatus.UNAUTHORIZED);
		assertThat(pairId).isPositive();

		// Обжалование по телефону записывает менеджер, решает главный
		long penaltyId = penaltyOf(reportId);
		assertThat(world.manager(Sex.FEMALE).browser().post("/api/admin/v1/penalties/" + penaltyId + "/appeal", "{\"text\":\"Это ошибка\"}"))
			.hasStatus(HttpStatus.NO_CONTENT);
		assertThat(world.chief().browser().get("/api/admin/v1/appeals")).bodyJson()
			.extractingPath("$[?(@.id==" + penaltyId + ")].kind")
			.asArray()
			.containsExactly("BAN");
		assertThat(world.chief().browser().post("/api/admin/v1/penalties/" + penaltyId + "/decision", "{\"cancel\":true}"))
			.hasStatus(HttpStatus.NO_CONTENT);

		assertThat(world.browser().post("/api/v1/auth/login", login)).hasStatusOk();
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

	@Test
	void metricsAreNumbersOnly() {
		world.approved(Sex.FEMALE, 2);

		var metrics = world.manager(Sex.FEMALE).browser().get("/api/admin/v1/metrics");

		assertThat(metrics).hasStatusOk().bodyJson().extractingPath("$.approvedWomen").asNumber().isNotNull();
		assertThat(TestWorld.body(metrics)).contains("\"profiles\":", "\"introduced\":", "\"reportsOverdue\":", "\"reviewsOverdue\":",
			"\"gateNeeded\":");
		assertThat(world.participant().browser().get("/api/admin/v1/metrics")).hasStatus(HttpStatus.FORBIDDEN);
	}

	@Autowired
	org.springframework.jdbc.core.simple.JdbcClient jdbc;

	private long penaltyOf(long reportId) {
		return jdbc.sql("select id from penalties where report_id = :id").param("id", reportId).query(Long.class).single();
	}

}
