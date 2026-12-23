package kg.kismet.pairing.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;

import kg.kismet.IntegrationTest;
import kg.kismet.MutableClock;
import kg.kismet.TestWorld;
import kg.kismet.TestWorld.Person;
import kg.kismet.shared.Sex;

@IntegrationTest
class CallTests {

	@Autowired
	TestWorld world;

	@Autowired
	PairingService pairing;

	@Autowired
	MutableClock clock;

	@Autowired
	JdbcClient jdbc;

	@Test
	void eachManagerHandlesOnlyOwnSide() {
		var couple = world.couple();
		long pairId = world.pair(couple[0], couple[1]);
		var menManager = world.manager(Sex.MALE);

		var tasks = menManager.browser().get("/api/admin/v1/pairs");
		assertThat(tasks).hasStatusOk().bodyJson().extractingPath("$[?(@.pairId==" + pairId + ")].side").asArray().containsExactly("MALE");
		assertThat(tasks).bodyJson().extractingPath("$[?(@.pairId==" + pairId + ")].task").asArray().containsExactly("CALL");
		// Менеджер парней видит телефон парня, но не девушки — даже если попросит «её сторону»
		var detail = menManager.browser().get("/api/admin/v1/pairs/" + pairId + "?side=FEMALE");
		assertThat(detail).bodyJson().extractingPath("$.phone").isEqualTo(couple[0].phone());
		assertThat(TestWorld.body(detail)).doesNotContain(couple[1].phone());
		assertThat(jdbc.sql("select count(*) from audit_log where action = 'phone.viewed_by_manager' and actor_id = :actor")
			.param("actor", menManager.userId())
			.query(Long.class)
			.single()).isEqualTo(1);
		// Главный видит обе стороны и обязан назвать, какую открывает
		assertThat(world.chief().browser().get("/api/admin/v1/pairs/" + pairId)).hasStatus(HttpStatus.UNPROCESSABLE_CONTENT);
		assertThat(world.chief().browser().get("/api/admin/v1/pairs")).bodyJson()
			.extractingPath("$[?(@.pairId==" + pairId + ")].side")
			.asArray()
			.containsExactlyInAnyOrder("MALE", "FEMALE");
		// Участнику панель закрыта
		assertThat(couple[0].browser().get("/api/admin/v1/pairs")).hasStatus(HttpStatus.FORBIDDEN);
		assertThat(couple[0].browser().post("/api/admin/v1/pairs/" + pairId + "/calls", "{\"outcome\":\"YES\"}"))
			.hasStatus(HttpStatus.FORBIDDEN);
	}

	@Test
	void refusalClosesPairWithoutTellingWhy() {
		var couple = world.couple();
		long pairId = world.pair(couple[0], couple[1]);

		assertThat(world.manager(Sex.FEMALE).browser().post("/api/admin/v1/pairs/" + pairId + "/calls", "{\"outcome\":\"NO\"}"))
			.hasStatus(HttpStatus.NO_CONTENT);

		var view = couple[0].browser().get("/api/v1/pairs");
		assertThat(view).bodyJson().extractingPath("$[0].stage").isEqualTo("CLOSED");
		assertThat(TestWorld.body(view)).doesNotContain("DECLINED").doesNotContain("Айжана");
	}

	@Test
	void thinkingMeansCallBackInTwoDays() {
		var couple = world.couple();
		long pairId = world.pair(couple[0], couple[1]);
		var manager = world.manager(Sex.FEMALE);

		manager.browser().post("/api/admin/v1/pairs/" + pairId + "/calls", "{\"outcome\":\"THINKING\",\"note\":\"просила подумать\"}");

		var task = "$[?(@.pairId==" + pairId + ")]";
		assertThat(manager.browser().get("/api/admin/v1/pairs")).bodyJson().extractingPath(task + ".overdue").asArray().containsExactly(false);
		clock.advance(Duration.ofDays(2).plusMinutes(1));
		var later = manager.browser().get("/api/admin/v1/pairs");
		assertThat(later).bodyJson().extractingPath(task + ".overdue").asArray().containsExactly(true);
		assertThat(later).bodyJson().extractingPath(task + ".consent").asArray().containsExactly("THINKING");
	}

	/** Не дозвонились три раза — пауза 7 дней и сообщение обоим; после паузы ещё три попытки — пара закрыта. */
	@Test
	void threeUnansweredCallsPauseThenClose() {
		var couple = world.couple();
		long pairId = world.pair(couple[0], couple[1]);
		var manager = world.manager(Sex.MALE);
		var noAnswer = "{\"outcome\":\"NO_ANSWER\"}";

		for (int i = 0; i < 3; i++) {
			assertThat(manager.browser().post("/api/admin/v1/pairs/" + pairId + "/calls", noAnswer)).hasStatus(HttpStatus.NO_CONTENT);
		}
		assertThat(couple[1].browser().get("/api/v1/pairs")).bodyJson().extractingPath("$[0].stage").isEqualTo("PAUSED");
		assertThat(TestWorld.body(couple[1].browser().get("/api/v1/notifications"))).contains("pair.paused");
		assertThat(manager.browser().post("/api/admin/v1/pairs/" + pairId + "/calls", noAnswer)).hasStatus(HttpStatus.CONFLICT);

		clock.advance(Duration.ofDays(6));
		pairing.sweep();
		assertThat(couple[1].browser().get("/api/v1/pairs")).bodyJson().extractingPath("$[0].stage").isEqualTo("PAUSED");
		clock.advance(Duration.ofDays(1).plusMinutes(1));
		pairing.sweep();
		assertThat(couple[1].browser().get("/api/v1/pairs")).bodyJson().extractingPath("$[0].stage").isEqualTo("CALLING");
		// После паузы у менеджера новый срок на звонок, а не «срок вышел» с первой секунды
		assertThat(manager.browser().get("/api/admin/v1/pairs")).bodyJson()
			.extractingPath("$[?(@.pairId==" + pairId + ")].overdue")
			.asArray()
			.containsExactly(false);

		for (int i = 0; i < 3; i++) {
			manager.browser().post("/api/admin/v1/pairs/" + pairId + "/calls", noAnswer);
		}
		assertThat(couple[1].browser().get("/api/v1/pairs")).bodyJson().extractingPath("$[0].stage").isEqualTo("CLOSED");
	}

	/** Сватовство: у обоих закрываются остальные пары и снимаются ждущие интересы — никто не ждёт зря. */
	@Test
	void engagementClosesOtherPairsAndWithdrawsWaitingInterests() {
		var people = world.group(1, 3);
		Person man = people[0];
		long engaged = world.pair(man, people[1]);
		world.pair(man, people[2]);
		assertThat(people[3].browser().post("/api/v1/candidates/" + world.profileOf(man) + "/interest", null)).hasStatusOk();
		var womenManager = world.manager(Sex.FEMALE);
		womenManager.browser().post("/api/admin/v1/pairs/" + engaged + "/calls", "{\"outcome\":\"YES\"}");
		world.manager(Sex.MALE).browser().post("/api/admin/v1/pairs/" + engaged + "/calls", "{\"outcome\":\"YES\"}");

		assertThat(womenManager.browser().post("/api/admin/v1/pairs/" + engaged + "/followup", "{\"outcome\":\"ENGAGED\"}"))
			.hasStatus(HttpStatus.NO_CONTENT);

		assertThat(people[1].browser().get("/api/v1/pairs")).bodyJson().extractingPath("$[0].stage").isEqualTo("ENGAGED");
		var other = people[2].browser().get("/api/v1/pairs");
		assertThat(other).bodyJson().extractingPath("$[0].stage").isEqualTo("CLOSED");
		assertThat(TestWorld.body(other)).doesNotContain("ENGAGED").doesNotContain("Азамат");
		assertThat(people[3].browser().get("/api/v1/interests")).bodyJson().extractingPath("$.pending.length()").isEqualTo(0);
	}

	@Test
	void pressureGoesToChiefAndPhoneIsNotShared() {
		var couple = world.couple();
		long pairId = world.pair(couple[0], couple[1]);
		var womenManager = world.manager(Sex.FEMALE);
		world.manager(Sex.MALE).browser().post("/api/admin/v1/pairs/" + pairId + "/calls", "{\"outcome\":\"YES\"}");

		assertThat(womenManager.browser().post("/api/admin/v1/pairs/" + pairId + "/calls", "{\"outcome\":\"PRESSURE\"}"))
			.hasStatus(HttpStatus.NO_CONTENT);

		assertThat(couple[0].browser().get("/api/v1/pairs")).bodyJson().extractingPath("$[0].phone").isNull();
		assertThat(womenManager.browser().post("/api/admin/v1/pairs/" + pairId + "/calls", "{\"outcome\":\"YES\"}"))
			.hasStatus(HttpStatus.CONFLICT);
		assertThat(womenManager.browser().post("/api/admin/v1/pairs/" + pairId + "/resolve", "{\"resume\":true}"))
			.hasStatus(HttpStatus.FORBIDDEN);
		assertThat(world.chief().browser().get("/api/admin/v1/pairs")).bodyJson()
			.extractingPath("$[?(@.pairId==" + pairId + ")].task")
			.asArray()
			.containsExactly("ESCALATED");

		assertThat(world.chief().browser().post("/api/admin/v1/pairs/" + pairId + "/resolve", "{\"resume\":false}"))
			.hasStatus(HttpStatus.NO_CONTENT);
		assertThat(couple[0].browser().get("/api/v1/pairs")).bodyJson().extractingPath("$[0].stage").isEqualTo("CLOSED");
	}

	/**
	 * После сватовства анкету скрывает сервис, и вернуть её в подбор одной кнопкой нельзя. Если
	 * сватовство не состоялось, человек сначала сам закрывает пару («мы расстались»).
	 */
	@Test
	void engagedProfileReturnsToMatchingOnlyAfterPairIsEnded() {
		var couple = world.couple();
		Person man = couple[0];
		Person woman = couple[1];
		long manId = world.profileOf(man);
		long pairId = world.pair(man, woman);
		var womenManager = world.manager(Sex.FEMALE);
		womenManager.browser().post("/api/admin/v1/pairs/" + pairId + "/calls", "{\"outcome\":\"YES\",\"companionPhone\":\"0555 333 444\"}");
		world.manager(Sex.MALE).browser().post("/api/admin/v1/pairs/" + pairId + "/calls", "{\"outcome\":\"YES\",\"companionPhone\":\"0555 111 222\"}");
		assertThat(companions(pairId)).isEqualTo(2);

		assertThat(womenManager.browser().post("/api/admin/v1/pairs/" + pairId + "/followup", "{\"outcome\":\"ENGAGED\"}"))
			.hasStatus(HttpStatus.NO_CONTENT);

		// Телефоны сопровождающих после сватовства не нужны и стёрты
		assertThat(companions(pairId)).isZero();
		assertThat(man.browser().put("/api/v1/profiles/" + manId + "/hidden", "{\"hidden\":false}")).hasStatus(HttpStatus.CONFLICT)
			.bodyJson()
			.extractingPath("$.code")
			.isEqualTo("profile.engaged");
		assertThat(man.browser().get("/api/v1/candidates")).bodyJson().extractingPath("$.state").isEqualTo("HIDDEN");

		assertThat(man.browser().post("/api/v1/pairs/" + pairId + "/stop", null)).hasStatus(HttpStatus.NO_CONTENT);

		assertThat(woman.browser().get("/api/v1/pairs")).bodyJson().extractingPath("$[0].stage").isEqualTo("CLOSED");
		assertThat(jdbc.sql("select closed_reason from pairs where id = :id").param("id", pairId).query(String.class).single())
			.isEqualTo("ENGAGEMENT_ENDED");
		assertThat(man.browser().put("/api/v1/profiles/" + manId + "/hidden", "{\"hidden\":false}")).hasStatusOk()
			.bodyJson()
			.extractingPath("$.hidden")
			.isEqualTo(false);
		assertThat(man.browser().get("/api/v1/candidates")).bodyJson().extractingPath("$.state").isEqualTo("READY");
	}

	private int companions(long pairId) {
		return jdbc.sql("""
				select (male_companion_sealed is not null)::int + (female_companion_sealed is not null)::int
				from pairs where id = :id""").param("id", pairId).query(Integer.class).single();
	}

	@Test
	void afterIntroductionSiteAsksAboutMeetingAndManagerFollowsUp() {
		var couple = world.couple();
		Person man = couple[0];
		Person woman = couple[1];
		long pairId = world.pair(man, woman);
		var womenManager = world.manager(Sex.FEMALE);
		womenManager.browser().post("/api/admin/v1/pairs/" + pairId + "/calls", "{\"outcome\":\"YES\"}");
		world.manager(Sex.MALE).browser().post("/api/admin/v1/pairs/" + pairId + "/calls", "{\"outcome\":\"YES\"}");
		var mine = "$[?(@.pairId==" + pairId + ")]";

		assertThat(man.browser().get("/api/v1/pairs")).bodyJson().extractingPath("$[0].askMet").isEqualTo(false);
		assertThat(womenManager.browser().get("/api/admin/v1/pairs")).bodyJson().extractingPath(mine).asArray().isEmpty();

		// 3-й день: сайт спрашивает; ответ второй стороне не виден
		clock.advance(Duration.ofDays(3).plusMinutes(1));
		assertThat(man.browser().get("/api/v1/pairs")).bodyJson().extractingPath("$[0].askMet").isEqualTo(true);
		assertThat(man.browser().post("/api/v1/pairs/" + pairId + "/met", "{\"answer\":\"YES\"}")).hasStatus(HttpStatus.NO_CONTENT);
		assertThat(man.browser().get("/api/v1/pairs")).bodyJson().extractingPath("$[0].askMet").isEqualTo(false);
		var hers = woman.browser().get("/api/v1/pairs");
		assertThat(hers).bodyJson().extractingPath("$[0].askMet").isEqualTo(true);
		assertThat(hers).bodyJson().extractingPath("$[0].myMetAnswer").isNull();

		// 7-й день: звонок менеджера
		clock.advance(Duration.ofDays(4));
		assertThat(womenManager.browser().get("/api/admin/v1/pairs")).bodyJson().extractingPath(mine + ".task").asArray().containsExactly("FOLLOWUP");
		assertThat(womenManager.browser().post("/api/admin/v1/pairs/" + pairId + "/followup", "{\"outcome\":\"CONTINUING\"}"))
			.hasStatus(HttpStatus.NO_CONTENT);
		assertThat(womenManager.browser().get("/api/admin/v1/pairs")).bodyJson().extractingPath(mine).asArray().isEmpty();

		// 30-й день: сватовство — обе анкеты уходят из подбора
		clock.advance(Duration.ofDays(23));
		assertThat(womenManager.browser().get("/api/admin/v1/pairs")).bodyJson().extractingPath(mine + ".task").asArray().containsExactly("FOLLOWUP");
		assertThat(womenManager.browser().post("/api/admin/v1/pairs/" + pairId + "/followup", "{\"outcome\":\"ENGAGED\"}"))
			.hasStatus(HttpStatus.NO_CONTENT);
		assertThat(man.browser().get("/api/v1/pairs")).bodyJson().extractingPath("$[0].stage").isEqualTo("ENGAGED");
		assertThat(man.browser().get("/api/v1/candidates")).bodyJson().extractingPath("$.state").isEqualTo("HIDDEN");
		assertThat(woman.browser().get("/api/v1/profiles/" + world.profileOf(woman))).bodyJson().extractingPath("$.hidden").isEqualTo(true);
	}

}
