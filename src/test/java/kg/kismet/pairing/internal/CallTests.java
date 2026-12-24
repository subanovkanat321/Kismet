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
	PairLifecycle lifecycle;

	@Autowired
	PairRepository pairs;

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
		assertThat(world.chief().browser().get("/api/admin/v1/pairs/" + pairId)).hasStatus(HttpStatus.UNPROCESSABLE_CONTENT)
			.bodyJson()
			.extractingPath("$.code")
			.isEqualTo("pair.side_required");
		assertThat(world.chief().browser().get("/api/admin/v1/pairs")).bodyJson()
			.extractingPath("$[?(@.pairId==" + pairId + ")].side")
			.asArray()
			.containsExactlyInAnyOrder("MALE", "FEMALE");
		// Участнику панель закрыта
		assertThat(couple[0].browser().get("/api/admin/v1/pairs")).hasStatus(HttpStatus.FORBIDDEN);
		assertThat(couple[0].browser().post("/api/admin/v1/pairs/" + pairId + "/calls", "{\"outcome\":\"YES\"}"))
			.hasStatus(HttpStatus.FORBIDDEN);
	}

	/**
	 * Главный менеджер открывает дело любой стороны, назвав её. У менеджера, чья сторона уже ответила
	 * «да», дела по паре нет, пока не ответит вторая сторона, и второй раз ответ не записывается.
	 */
	@Test
	void chiefOpensEitherSideAndAnsweredSideHasNothingToDo() {
		var couple = world.couple();
		long pairId = world.pair(couple[0], couple[1]);
		var chief = world.chief();
		var menManager = world.manager(Sex.MALE);
		var calls = "/api/admin/v1/pairs/" + pairId + "/calls";

		assertThat(chief.browser().get("/api/admin/v1/pairs/" + pairId + "?side=MALE")).hasStatusOk().bodyJson()
			.extractingPath("$.phone")
			.isEqualTo(couple[0].phone());
		assertThat(chief.browser().get("/api/admin/v1/pairs/" + pairId + "?side=FEMALE")).hasStatusOk().bodyJson()
			.extractingPath("$.phone")
			.isEqualTo(couple[1].phone());

		assertThat(menManager.browser().post(calls, "{\"outcome\":\"YES\"}")).hasStatus(HttpStatus.NO_CONTENT);
		refused(menManager.browser().get("/api/admin/v1/pairs/" + pairId), HttpStatus.CONFLICT, "pair.nothing_to_do");
		refused(menManager.browser().post(calls, "{\"outcome\":\"NO\"}"), HttpStatus.CONFLICT, "pair.already_answered");
		// Девушка ещё не ответила: пара по-прежнему ждёт звонка, телефон никому не передан
		assertThat(couple[1].browser().get("/api/v1/pairs")).bodyJson().extractingPath("$[0].stage").isEqualTo("CALLING");
		assertThat(couple[1].browser().get("/api/v1/pairs")).bodyJson().extractingPath("$[0].phone").isNull();

		refused(menManager.browser().get("/api/admin/v1/pairs/999999999"), HttpStatus.NOT_FOUND, "pair.not_found");
		refused(menManager.browser().post("/api/admin/v1/pairs/999999999/calls", "{\"outcome\":\"YES\"}"), HttpStatus.NOT_FOUND,
				"pair.not_found");
	}

	/**
	 * Через неделю после знакомства пара говорит, что рассталась. Записывает это менеджер девушки
	 * (эти звонки ведёт он один); пара закрывается, и второй раз её не закрыть.
	 */
	@Test
	void followupThatPairHasEndedClosesIt() {
		var couple = world.couple();
		long pairId = world.pair(couple[0], couple[1]);
		var womenManager = world.manager(Sex.FEMALE);
		var menManager = world.manager(Sex.MALE);
		womenManager.browser().post("/api/admin/v1/pairs/" + pairId + "/calls", "{\"outcome\":\"YES\"}");
		menManager.browser().post("/api/admin/v1/pairs/" + pairId + "/calls", "{\"outcome\":\"YES\"}");
		assertThat(couple[0].browser().get("/api/v1/pairs")).bodyJson().extractingPath("$[0].stage").isEqualTo("INTRODUCED");
		var url = "/api/admin/v1/pairs/" + pairId + "/followup";
		var ended = "{\"outcome\":\"ENDED\"}";

		refused(menManager.browser().post(url, ended), HttpStatus.FORBIDDEN, "access.denied");
		assertThat(couple[0].browser().get("/api/v1/pairs")).bodyJson().extractingPath("$[0].stage").isEqualTo("INTRODUCED");

		// О расставании люди сообщают, когда оно случилось: срока звонка ждать не нужно
		assertThat(womenManager.browser().post(url, ended)).hasStatus(HttpStatus.NO_CONTENT);

		assertThat(couple[0].browser().get("/api/v1/pairs")).bodyJson().extractingPath("$[0].stage").isEqualTo("CLOSED");
		assertThat(couple[1].browser().get("/api/v1/pairs")).bodyJson().extractingPath("$[0].phone").isNull();
		refused(womenManager.browser().post(url, ended), HttpStatus.NOT_FOUND, "pair.not_found");
		assertThat(jdbc.sql("select count(*) from pair_events where pair_id = :id and type = 'FOLLOWUP_ENDED'")
			.param("id", pairId)
			.query(Long.class)
			.single()).isEqualTo(1);
	}

	private static void refused(org.springframework.test.web.servlet.assertj.MvcTestResult result, HttpStatus status, String code) {
		assertThat(result).hasStatus(status).bodyJson().extractingPath("$.code").isEqualTo(code);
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
		assertThat(manager.browser().post("/api/admin/v1/pairs/" + pairId + "/calls", noAnswer)).hasStatus(HttpStatus.CONFLICT)
			.bodyJson()
			.extractingPath("$.code")
			.isEqualTo("pair.not_calling");

		clock.advance(Duration.ofDays(6));
		lifecycle.sweep();
		assertThat(couple[1].browser().get("/api/v1/pairs")).bodyJson().extractingPath("$[0].stage").isEqualTo("PAUSED");
		clock.advance(Duration.ofDays(1).plusMinutes(1));
		lifecycle.sweep();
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

	/**
	 * Пауза и «перезвонить через два дня» вместе: после паузы срок новый у обеих сторон. Личный срок
	 * девушки вышел, пока пара стояла на паузе, и без сброса её менеджер увидел бы дело просроченным.
	 */
	@Test
	void afterPauseBothSidesGetFreshDeadline() {
		var couple = world.couple();
		long pairId = world.pair(couple[0], couple[1]);
		world.manager(Sex.FEMALE).browser().post("/api/admin/v1/pairs/" + pairId + "/calls", "{\"outcome\":\"THINKING\"}");
		var menManager = world.manager(Sex.MALE);
		for (int i = 0; i < 3; i++) {
			menManager.browser().post("/api/admin/v1/pairs/" + pairId + "/calls", "{\"outcome\":\"NO_ANSWER\"}");
		}

		clock.advance(Duration.ofDays(7).plusMinutes(1));
		lifecycle.sweep();

		var tasks = world.chief().browser().get("/api/admin/v1/pairs");
		assertThat(tasks).bodyJson().extractingPath("$[?(@.pairId==" + pairId + ")].overdue").asArray().containsExactly(false, false);
		assertThat(tasks).bodyJson().extractingPath("$[?(@.pairId==" + pairId + ")].attempts").asArray().containsExactly(0, 0);
	}

	/**
	 * Главный менеджер вернул пару к звонкам: у менеджеров новый срок и попытки с нуля, как после паузы.
	 * Старый срок вышел, пока дело лежало у главного, — с ним пара вернулась бы уже просроченной.
	 */
	@Test
	void chiefReturnsPairToCallsWithFreshDeadline() {
		var couple = world.couple();
		long pairId = world.pair(couple[0], couple[1]);
		var mine = "$[?(@.pairId==" + pairId + ")]";
		var menManager = world.manager(Sex.MALE);
		for (int i = 0; i < 2; i++) {
			menManager.browser().post("/api/admin/v1/pairs/" + pairId + "/calls", "{\"outcome\":\"NO_ANSWER\"}");
		}
		var womenManager = world.manager(Sex.FEMALE);
		womenManager.browser().post("/api/admin/v1/pairs/" + pairId + "/calls", "{\"outcome\":\"THINKING\"}");
		womenManager.browser().post("/api/admin/v1/pairs/" + pairId + "/calls", "{\"outcome\":\"PRESSURE\"}");
		// срок первого звонка (3 дня) и срок «перезвонить» (2 дня) выходят, пока дело у главного
		clock.advance(Duration.ofDays(4));

		assertThat(world.chief().browser().post("/api/admin/v1/pairs/" + pairId + "/resolve", "{\"resume\":true}"))
			.hasStatus(HttpStatus.NO_CONTENT);

		var tasks = world.chief().browser().get("/api/admin/v1/pairs");
		assertThat(tasks).bodyJson().extractingPath(mine + ".task").asArray().containsExactly("CALL", "CALL");
		assertThat(tasks).bodyJson().extractingPath(mine + ".overdue").asArray().containsExactly(false, false);
		assertThat(tasks).bodyJson().extractingPath(mine + ".attempts").asArray().containsExactly(0, 0);
		assertThat(jdbc.sql("select count(*) from audit_log where action = 'pair.escalation_resumed' and subject_id = :pair and actor_id = :chief")
			.param("pair", pairId)
			.param("chief", world.chief().userId())
			.query(Long.class)
			.single()).isEqualTo(1);
		// срок снова идёт: через три дня дело просрочено
		clock.advance(Duration.ofDays(3).plusMinutes(1));
		assertThat(menManager.browser().get("/api/admin/v1/pairs")).bodyJson().extractingPath(mine + ".overdue").asArray().containsExactly(true);
	}

	/**
	 * «Продолжают общаться» записывается один раз и только когда звонку подошёл срок. Повторный запрос
	 * (двойное нажатие, повтор при плохой связи) не должен отметить заодно и звонок 30-го дня.
	 */
	@Test
	void followupIsRecordedOnceAndOnlyWhenDue() {
		var couple = world.couple();
		long pairId = world.pair(couple[0], couple[1]);
		var womenManager = world.manager(Sex.FEMALE);
		womenManager.browser().post("/api/admin/v1/pairs/" + pairId + "/calls", "{\"outcome\":\"YES\"}");
		world.manager(Sex.MALE).browser().post("/api/admin/v1/pairs/" + pairId + "/calls", "{\"outcome\":\"YES\"}");
		var continuing = "{\"outcome\":\"CONTINUING\"}";
		var url = "/api/admin/v1/pairs/" + pairId + "/followup";

		// день знакомства: звонить ещё рано
		assertThat(womenManager.browser().post(url, continuing)).hasStatus(HttpStatus.CONFLICT)
			.bodyJson()
			.extractingPath("$.code")
			.isEqualTo("pair.nothing_to_do");
		assertThat(followups(pairId)).isEqualTo("0/0");

		clock.advance(Duration.ofDays(7).plusMinutes(1));
		assertThat(womenManager.browser().post(url, continuing)).hasStatus(HttpStatus.NO_CONTENT);
		assertThat(womenManager.browser().post(url, continuing)).hasStatus(HttpStatus.CONFLICT);
		assertThat(followups(pairId)).isEqualTo("1/0");

		clock.advance(Duration.ofDays(23));
		assertThat(womenManager.browser().post(url, continuing)).hasStatus(HttpStatus.NO_CONTENT);
		assertThat(womenManager.browser().post(url, continuing)).hasStatus(HttpStatus.CONFLICT);
		assertThat(followups(pairId)).isEqualTo("1/1");
		// в историю пары попали ровно два звонка
		assertThat(jdbc.sql("select count(*) from pair_events where pair_id = :id and type = 'FOLLOWUP_CONTINUING'")
			.param("id", pairId)
			.query(Long.class)
			.single()).isEqualTo(2);
	}

	/** Отмечены ли звонки 7-го и 30-го дня: «1/0» — первый сделан, второй нет. */
	private String followups(long pairId) {
		return jdbc.sql("select (followup7_at is not null)::int || '/' || (followup30_at is not null)::int from pairs where id = :id")
			.param("id", pairId)
			.query(String.class)
			.single();
	}

	/**
	 * Пару закрывают двое сразу: она нажала «остановить», а он в ту же секунду её заблокировал. Оба
	 * успели прочитать пару открытой, но закрывает её только первый: одна причина, одна запись в
	 * истории и по одному сообщению каждому.
	 */
	@Test
	void pairClosedByTwoAtOnceIsClosedOnce() {
		var couple = world.couple();
		long pairId = world.pair(couple[0], couple[1]);
		// так пару видит каждый из двоих: она ещё открыта
		var seenOpen = pairs.find(pairId).orElseThrow();

		lifecycle.close(seenOpen, couple[1].userId(), "STOPPED");
		lifecycle.close(seenOpen, couple[0].userId(), "BLOCKED");

		assertThat(jdbc.sql("select closed_reason from pairs where id = :id").param("id", pairId).query(String.class).single())
			.isEqualTo("STOPPED");
		assertThat(jdbc.sql("select count(*) from pair_events where pair_id = :id and type = 'CLOSED'")
			.param("id", pairId)
			.query(Long.class)
			.single()).isEqualTo(1);
		assertThat(jdbc.sql("select count(*) from audit_log where action = 'pair.closed' and subject_id = :id")
			.param("id", pairId)
			.query(Long.class)
			.single()).isEqualTo(1);
		for (var person : couple) {
			assertThat(jdbc.sql("select count(*) from notifications where user_id = :user and code = 'pair.closed' and subject = :pair")
				.param("user", person.userId())
				.param("pair", pairId)
				.query(Long.class)
				.single()).isEqualTo(1);
		}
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
		refused(womenManager.browser().post("/api/admin/v1/pairs/" + pairId + "/calls", "{\"outcome\":\"YES\"}"), HttpStatus.CONFLICT,
				"pair.not_calling");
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
