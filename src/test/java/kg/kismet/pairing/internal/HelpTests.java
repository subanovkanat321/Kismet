package kg.kismet.pairing.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

import kg.kismet.IntegrationTest;
import kg.kismet.MutableClock;
import kg.kismet.TestWorld;
import kg.kismet.TestWorld.Person;
import kg.kismet.shared.Sex;

/**
 * Менеджер и пара. Знакомятся двое сами; менеджер звонит, только когда человек позвал его на помощь,
 * а дело о давлении решает главный менеджер.
 */
@IntegrationTest
class HelpTests {

	@Autowired
	TestWorld world;

	@Autowired
	PairLifecycle lifecycle;

	@Autowired
	MutableClock clock;

	@Autowired
	JdbcClient jdbc;

	/**
	 * Просьба о помощи — дело менеджеру своего пола: он видит имя и телефон только своей стороны.
	 * Пока человек не позвал, дела нет ни у кого. Второй человек в паре о просьбе не узнаёт.
	 */
	@Test
	void managerCallsOnlyWhoAskedAndOnlyOwnSide() {
		var couple = world.couple();
		Person man = couple[0];
		Person woman = couple[1];
		long pairId = world.pair(man, woman);
		var womenManager = world.manager(Sex.FEMALE);
		var menManager = world.manager(Sex.MALE);
		var mine = "$[?(@.pairId==" + pairId + ")]";
		assertThat(world.chief().browser().get("/api/admin/v1/pairs")).hasStatusOk().bodyJson().extractingPath(mine).asArray().isEmpty();

		assertThat(woman.browser().post("/api/v1/pairs/" + pairId + "/help", null)).hasStatus(HttpStatus.NO_CONTENT);
		var askedAt = helpAskedAt(pairId);
		// Второе нажатие, через час: второго дела оно не создаёт и срок звонка не отодвигает —
		// иначе, нажимая кнопку снова, человек сам откладывал бы звонок
		clock.advance(Duration.ofHours(1));
		assertThat(woman.browser().post("/api/v1/pairs/" + pairId + "/help", "{\"pressure\":false}")).hasStatus(HttpStatus.NO_CONTENT);
		assertThat(helpAskedAt(pairId)).isEqualTo(askedAt);
		assertThat(jdbc.sql("select count(*) from pair_events where pair_id = :id and type = 'HELP_ASKED_FEMALE'")
			.param("id", pairId)
			.query(Long.class)
			.single()).isEqualTo(1);
		assertThat(jdbc.sql("select count(*) from audit_log where action = 'pair.help_asked' and actor_id = :actor")
			.param("actor", woman.userId())
			.query(Long.class)
			.single()).isEqualTo(1);

		assertThat(woman.browser().get("/api/v1/pairs")).bodyJson().extractingPath("$[0].helpAsked").isEqualTo(true);
		var his = man.browser().get("/api/v1/pairs");
		assertThat(his).bodyJson().extractingPath("$[0].helpAsked").isEqualTo(false);
		assertThat(TestWorld.body(man.browser().get("/api/v1/notifications"))).doesNotContain("help");

		var tasks = womenManager.browser().get("/api/admin/v1/pairs");
		assertThat(tasks).hasStatusOk().bodyJson().extractingPath(mine + ".task").asArray().containsExactly("HELP");
		assertThat(tasks).bodyJson().extractingPath(mine + ".side").asArray().containsExactly("FEMALE");
		assertThat(tasks).bodyJson().extractingPath(mine + ".profileNumber").asArray().containsExactly((int) world.profileOf(woman));
		assertThat(tasks).bodyJson().extractingPath(mine + ".overdue").asArray().containsExactly(false);
		assertThat(menManager.browser().get("/api/admin/v1/pairs")).bodyJson().extractingPath(mine).asArray().isEmpty();
		assertThat(world.chief().browser().get("/api/admin/v1/pairs")).bodyJson().extractingPath(mine + ".side").asArray().containsExactly("FEMALE");

		// Менеджер девушек видит её имя и телефон — и ничего о парне
		var detail = womenManager.browser().get("/api/admin/v1/pairs/" + pairId + "?side=MALE");
		assertThat(detail).hasStatusOk().bodyJson().extractingPath("$.name").isEqualTo("Айжана");
		assertThat(detail).bodyJson().extractingPath("$.phone").isEqualTo(woman.phone());
		assertThat(TestWorld.body(detail)).doesNotContain(man.phone());
		assertThat(jdbc.sql("select count(*) from audit_log where action = 'phone.viewed_by_manager' and actor_id = :actor")
			.param("actor", womenManager.userId())
			.query(Long.class)
			.single()).isEqualTo(1);
		// Менеджеру парней звонить некому: парень не просил. Его телефон менеджер не получает
		refused(menManager.browser().get("/api/admin/v1/pairs/" + pairId), HttpStatus.CONFLICT, "pair.nothing_to_do");
		assertThat(jdbc.sql("select count(*) from audit_log where action = 'phone.viewed_by_manager' and actor_id = :actor")
			.param("actor", menManager.userId())
			.query(Long.class)
			.single()).isZero();
		refused(menManager.browser().post("/api/admin/v1/pairs/" + pairId + "/help", "{\"outcome\":\"DONE\"}"), HttpStatus.CONFLICT,
				"pair.nothing_to_do");
		// Главный видит обе стороны и обязан назвать, какую открывает
		refused(world.chief().browser().get("/api/admin/v1/pairs/" + pairId), HttpStatus.UNPROCESSABLE_CONTENT, "pair.side_required");
		refused(world.chief().browser().get("/api/admin/v1/pairs/" + pairId + "?side=MALE"), HttpStatus.CONFLICT, "pair.nothing_to_do");
		assertThat(world.chief().browser().get("/api/admin/v1/pairs/" + pairId + "?side=FEMALE")).hasStatusOk()
			.bodyJson()
			.extractingPath("$.phone")
			.isEqualTo(woman.phone());
		refused(womenManager.browser().get("/api/admin/v1/pairs/999999999"), HttpStatus.NOT_FOUND, "pair.not_found");
		refused(womenManager.browser().post("/api/admin/v1/pairs/999999999/help", "{\"outcome\":\"DONE\"}"), HttpStatus.NOT_FOUND,
				"pair.not_found");
		// Участнику панель закрыта
		assertThat(man.browser().get("/api/admin/v1/pairs")).hasStatus(HttpStatus.FORBIDDEN);
		assertThat(man.browser().post("/api/admin/v1/pairs/" + pairId + "/help", "{\"outcome\":\"DONE\"}")).hasStatus(HttpStatus.FORBIDDEN);
	}

	/** Поговорили — просьба закрыта, заметка менеджера осталась в истории пары. Человек может снять просьбу и сам. */
	@Test
	void talkOrCancelClosesRequest() {
		var couple = world.couple();
		Person woman = couple[1];
		long pairId = world.pair(couple[0], woman);
		var womenManager = world.manager(Sex.FEMALE);
		var mine = "$[?(@.pairId==" + pairId + ")]";
		var help = "/api/v1/pairs/" + pairId + "/help";
		woman.browser().post(help, null);

		assertThat(womenManager.browser().post("/api/admin/v1/pairs/" + pairId + "/help", "{\"outcome\":\"DONE\",\"note\":\" обсудили встречу \"}"))
			.hasStatus(HttpStatus.NO_CONTENT);

		assertThat(womenManager.browser().get("/api/admin/v1/pairs")).bodyJson().extractingPath(mine).asArray().isEmpty();
		assertThat(woman.browser().get("/api/v1/pairs")).bodyJson().extractingPath("$[0].helpAsked").isEqualTo(false);
		assertThat(jdbc.sql("select note from pair_events where pair_id = :id and type = 'HELP_FEMALE_DONE'")
			.param("id", pairId)
			.query(String.class)
			.single()).isEqualTo("обсудили встречу");
		refused(womenManager.browser().post("/api/admin/v1/pairs/" + pairId + "/help", "{\"outcome\":\"DONE\"}"), HttpStatus.CONFLICT,
				"pair.nothing_to_do");
		// пара при этом идёт своим чередом
		assertThat(woman.browser().get("/api/v1/pairs")).bodyJson().extractingPath("$[0].stage").isEqualTo("MUTUAL");

		// Позвала снова — и передумала
		woman.browser().post(help, null);
		assertThat(womenManager.browser().get("/api/admin/v1/pairs")).bodyJson().extractingPath(mine).asArray().hasSize(1);
		assertThat(woman.browser().delete(help)).hasStatus(HttpStatus.NO_CONTENT);
		assertThat(woman.browser().delete(help)).hasStatus(HttpStatus.NO_CONTENT);
		assertThat(womenManager.browser().get("/api/admin/v1/pairs")).bodyJson().extractingPath(mine).asArray().isEmpty();
		assertThat(jdbc.sql("select count(*) from pair_events where pair_id = :id and type = 'HELP_CANCELLED_FEMALE'")
			.param("id", pairId)
			.query(Long.class)
			.single()).isEqualTo(1);
	}

	/**
	 * Не дозвонились три раза — просьба закрывается, а человеку приходит сообщение: он может позвать
	 * менеджера снова, и счёт начнётся с нуля. Второй человек в паре об этом не узнаёт.
	 */
	@Test
	void threeUnansweredCallsCloseRequestAndTellPerson() {
		var couple = world.couple();
		Person man = couple[0];
		long pairId = world.pair(man, couple[1]);
		var manager = world.manager(Sex.MALE);
		var mine = "$[?(@.pairId==" + pairId + ")]";
		var noAnswer = "{\"outcome\":\"NO_ANSWER\"}";
		man.browser().post("/api/v1/pairs/" + pairId + "/help", null);

		for (int i = 0; i < 2; i++) {
			assertThat(manager.browser().post("/api/admin/v1/pairs/" + pairId + "/help", noAnswer)).hasStatus(HttpStatus.NO_CONTENT);
		}
		assertThat(manager.browser().get("/api/admin/v1/pairs")).bodyJson().extractingPath(mine + ".attempts").asArray().containsExactly(2);
		assertThat(notices(man, "pair.help_unreached", pairId)).isZero();

		assertThat(manager.browser().post("/api/admin/v1/pairs/" + pairId + "/help", noAnswer)).hasStatus(HttpStatus.NO_CONTENT);

		assertThat(manager.browser().get("/api/admin/v1/pairs")).bodyJson().extractingPath(mine).asArray().isEmpty();
		assertThat(notices(man, "pair.help_unreached", pairId)).isEqualTo(1);
		assertThat(notices(couple[1], "pair.help_unreached", pairId)).isZero();
		assertThat(man.browser().get("/api/v1/pairs")).bodyJson().extractingPath("$[0].helpAsked").isEqualTo(false);
		// пара из-за этого не закрывается
		assertThat(man.browser().get("/api/v1/pairs")).bodyJson().extractingPath("$[0].stage").isEqualTo("MUTUAL");

		man.browser().post("/api/v1/pairs/" + pairId + "/help", null);
		assertThat(manager.browser().get("/api/admin/v1/pairs")).bodyJson().extractingPath(mine + ".attempts").asArray().containsExactly(0);
	}

	/**
	 * Срок звонка по просьбе — 24 часа; «просрочено» в списке дел и в показателях считается одинаково:
	 * по людям, а не по парам. Позвали оба — это два дела и два просроченных звонка.
	 */
	@Test
	void helpIsOverdueAfter24Hours() {
		// Показатель один на всю базу. Чтобы за время теста его не сдвинула фоновая задача по сроку,
		// заранее закрываем всё, что она могла бы закрыть: пары прежних тестов выходят из срока сейчас
		clock.advance(Duration.ofDays(15));
		lifecycle.sweep();
		var couple = world.couple();
		long pairId = world.pair(couple[0], couple[1]);
		var manager = world.manager(Sex.FEMALE);
		var chief = world.chief();
		var mine = "$[?(@.pairId==" + pairId + ")]";
		for (var person : couple) {
			person.browser().post("/api/v1/pairs/" + pairId + "/help", null);
		}
		long before = TestWorld.number(chief.browser().get("/api/admin/v1/metrics"), "helpOverdue");

		clock.advance(Duration.ofHours(24).minusMinutes(1));
		assertThat(manager.browser().get("/api/admin/v1/pairs")).bodyJson().extractingPath(mine + ".overdue").asArray().containsExactly(false);
		assertThat(chief.browser().get("/api/admin/v1/pairs")).bodyJson().extractingPath(mine + ".overdue").asArray().containsExactly(false, false);
		assertThat(TestWorld.number(chief.browser().get("/api/admin/v1/metrics"), "helpOverdue")).isEqualTo(before);

		clock.advance(Duration.ofMinutes(2));
		assertThat(manager.browser().get("/api/admin/v1/pairs")).bodyJson().extractingPath(mine + ".overdue").asArray().containsExactly(true);
		assertThat(chief.browser().get("/api/admin/v1/pairs")).bodyJson().extractingPath(mine + ".overdue").asArray().containsExactly(true, true);
		assertThat(TestWorld.number(chief.browser().get("/api/admin/v1/metrics"), "helpOverdue")).isEqualTo(before + 2);
	}

	/**
	 * Менеджер услышал на звонке, что на человека давят: дело уходит главному менеджеру, согласие
	 * человека снимается, телефоны не открываются. Решает дело только главный менеджер — и называет,
	 * чьё сообщение он разобрал.
	 */
	@Test
	void pressureHeardByManagerGoesToChiefAndPhoneIsNotShared() {
		var couple = world.couple();
		Person man = couple[0];
		Person woman = couple[1];
		long pairId = world.pair(man, woman);
		var womenManager = world.manager(Sex.FEMALE);
		var mine = "$[?(@.pairId==" + pairId + ")]";
		var resolve = "/api/admin/v1/pairs/" + pairId + "/resolve";
		woman.browser().post("/api/v1/pairs/" + pairId + "/phones", null);
		woman.browser().post("/api/v1/pairs/" + pairId + "/help", null);
		assertThat(woman.browser().get("/api/v1/pairs")).bodyJson().extractingPath("$[0].agreed").isEqualTo(true);

		assertThat(womenManager.browser().post("/api/admin/v1/pairs/" + pairId + "/help", "{\"outcome\":\"PRESSURE\"}"))
			.hasStatus(HttpStatus.NO_CONTENT);

		// Её согласие снято: после возврата пары его нужно дать заново
		var hers = woman.browser().get("/api/v1/pairs");
		assertThat(hers).bodyJson().extractingPath("$[0].stage").isEqualTo("ESCALATED");
		assertThat(hers).bodyJson().extractingPath("$[0].agreed").isEqualTo(false);
		assertThat(jdbc.sql("select female_consent is null from pairs where id = :id").param("id", pairId).query(Boolean.class).single())
			.isTrue();
		// Он соглашается, как в обычной паре; телефоны не открываются
		assertThat(man.browser().post("/api/v1/pairs/" + pairId + "/phones", null)).hasStatus(HttpStatus.NO_CONTENT);
		assertThat(man.browser().get("/api/v1/pairs")).bodyJson().extractingPath("$[0].phone").isNull();
		assertThat(man.browser().get("/api/v1/pairs")).bodyJson().extractingPath("$[0].stage").isEqualTo("MUTUAL");
		// У менеджера дела больше нет, и решить его он не может
		assertThat(womenManager.browser().get("/api/admin/v1/pairs")).bodyJson().extractingPath(mine).asArray().isEmpty();
		refused(womenManager.browser().post("/api/admin/v1/pairs/" + pairId + "/help", "{\"outcome\":\"DONE\"}"), HttpStatus.CONFLICT,
				"pair.nothing_to_do");
		assertThat(womenManager.browser().post(resolve, "{\"side\":\"FEMALE\",\"resume\":true}")).hasStatus(HttpStatus.FORBIDDEN);
		var chief = world.chief();
		assertThat(chief.browser().get("/api/admin/v1/pairs")).bodyJson().extractingPath(mine + ".task").asArray().containsExactly("ESCALATED");
		// Решение и человека главный менеджер называет явно. Запрос без них ничего не меняет: закрытие необратимо
		for (var incomplete : List.of("{}", "{\"side\":\"FEMALE\"}", "{\"resume\":false}")) {
			refused(chief.browser().post(resolve, incomplete), HttpStatus.UNPROCESSABLE_CONTENT, "validation.failed");
		}
		// Парень о давлении не сообщал: решать по нему нечего, и пара остаётся как была
		refused(chief.browser().post(resolve, "{\"side\":\"MALE\",\"resume\":false}"), HttpStatus.CONFLICT, "pair.nothing_to_do");
		assertThat(woman.browser().get("/api/v1/pairs")).bodyJson().extractingPath("$[0].stage").isEqualTo("ESCALATED");
		// Итог звонка по делу о давлении не записывается: его закрывает решение
		refused(chief.browser().post("/api/admin/v1/pairs/" + pairId + "/help", "{\"side\":\"FEMALE\",\"outcome\":\"DONE\"}"),
				HttpStatus.CONFLICT, "pair.nothing_to_do");

		assertThat(chief.browser().post(resolve, "{\"side\":\"FEMALE\",\"resume\":false}")).hasStatus(HttpStatus.NO_CONTENT);

		var his = man.browser().get("/api/v1/pairs");
		assertThat(his).bodyJson().extractingPath("$[0].stage").isEqualTo("CLOSED");
		assertThat(TestWorld.body(his)).doesNotContain("PRESSURE").doesNotContain("Айжана");
		assertThat(jdbc.sql("select closed_reason from pairs where id = :id").param("id", pairId).query(String.class).single())
			.isEqualTo("PRESSURE");
		assertThat(chief.browser().get("/api/admin/v1/pairs")).bodyJson().extractingPath(mine).asArray().isEmpty();
		assertThat(woman.browser().get("/api/v1/pairs")).bodyJson().extractingPath("$[0].pressureReported").isEqualTo(false);
		assertThat(audits("pair.escalation_closed", pairId, chief)).isEqualTo(1);
		// Дело разобрано: повторить решение нельзя
		refused(chief.browser().post(resolve, "{\"side\":\"FEMALE\",\"resume\":true}"), HttpStatus.CONFLICT, "pair.nothing_to_do");
		refused(chief.browser().post("/api/admin/v1/pairs/999999999/resolve", "{\"side\":\"FEMALE\",\"resume\":true}"),
				HttpStatus.NOT_FOUND, "pair.not_found");
	}

	/**
	 * Главный менеджер вернул пару: двое снова решают сами, срок — прежний. Сдвинутый срок выдал бы
	 * второму человеку, что что-то произошло. Пока дело у главного менеджера, ответ сервера второму
	 * человеку не меняется ни на знак, а главный менеджер видит в деле, когда пара закроется по сроку.
	 */
	@Test
	void chiefReturnsPairAndDeadlineStaysTheSame() {
		var couple = world.couple();
		Person man = couple[0];
		Person woman = couple[1];
		long pairId = world.pair(man, woman);
		var chief = world.chief();
		var mine = "$[?(@.pairId==" + pairId + ")]";
		var deadline = clock.instant().plus(Duration.ofDays(14));
		clock.advance(Duration.ofDays(3));
		var before = TestWorld.body(man.browser().get("/api/v1/pairs"));

		woman.browser().post("/api/v1/pairs/" + pairId + "/help", "{\"pressure\":true}");

		assertThat(TestWorld.body(man.browser().get("/api/v1/pairs"))).isEqualTo(before);
		// Она видит своё сообщение и тот же срок: от сообщения он не меняется
		var hers = woman.browser().get("/api/v1/pairs");
		assertThat(hers).bodyJson().extractingPath("$[0].stage").isEqualTo("ESCALATED");
		assertThat(hers).bodyJson().extractingPath("$[0].pressureReported").isEqualTo(true);
		assertThat(OffsetDateTime.parse(TestWorld.text(hers, "decideBy")).toInstant()).isEqualTo(deadline);
		var task = chief.browser().get("/api/admin/v1/pairs");
		assertThat(task).bodyJson().extractingPath(mine + ".stage").asArray().containsExactly("ESCALATED");
		assertThat(task).bodyJson().extractingPath(mine + ".overdue").asArray().containsExactly(false);
		assertThat(task).bodyJson()
			.extractingPath(mine + ".decideBy")
			.asArray()
			.singleElement()
			.satisfies(value -> assertThat(OffsetDateTime.parse((String) value).toInstant()).isEqualTo(deadline));

		// Дело о давлении просрочено: главный менеджер должен был позвонить за 24 часа
		clock.advance(Duration.ofHours(25));
		assertThat(chief.browser().get("/api/admin/v1/pairs")).bodyJson().extractingPath(mine + ".overdue").asArray().containsExactly(true);
		// и в показателях оно считается так же, как в списке дел
		long overdue = TestWorld.number(chief.browser().get("/api/admin/v1/metrics"), "helpOverdue");

		assertThat(chief.browser().post("/api/admin/v1/pairs/" + pairId + "/resolve", "{\"side\":\"FEMALE\",\"resume\":true}"))
			.hasStatus(HttpStatus.NO_CONTENT);

		assertThat(TestWorld.number(chief.browser().get("/api/admin/v1/metrics"), "helpOverdue")).isEqualTo(overdue - 1);
		for (var person : couple) {
			var view = person.browser().get("/api/v1/pairs");
			assertThat(view).bodyJson().extractingPath("$[0].stage").isEqualTo("MUTUAL");
			assertThat(OffsetDateTime.parse(TestWorld.text(view, "decideBy")).toInstant()).isEqualTo(deadline);
		}
		assertThat(woman.browser().get("/api/v1/pairs")).bodyJson().extractingPath("$[0].pressureReported").isEqualTo(false);
		// Для него и теперь не изменилось ничего
		assertThat(TestWorld.body(man.browser().get("/api/v1/pairs"))).isEqualTo(before);
		assertThat(audits("pair.escalation_resumed", pairId, chief)).isEqualTo(1);
		assertThat(chief.browser().get("/api/admin/v1/pairs")).bodyJson().extractingPath(mine).asArray().isEmpty();
		// Срок прежний: на четырнадцатый день пара закрывается
		clock.advance(Duration.between(clock.instant(), deadline).plusMinutes(1));
		lifecycle.sweep();
		assertThat(man.browser().get("/api/v1/pairs")).bodyJson().extractingPath("$[0].stage").isEqualTo("CLOSED");
	}

	/**
	 * Срок решения назначается один раз и ни от чего не зависит: ни просьба о помощи, ни её итог, ни
	 * сообщение о давлении его не двигают и пару после срока не удерживают. Иначе по сроку второй
	 * человек понял бы, что первый обратился к менеджеру. Проверяется весь ответ сервера второму
	 * человеку: после каждого действия первого он тот же до последнего знака.
	 */
	@Test
	void deadlineDoesNotDependOnHelpOrPressure() {
		var manager = world.manager(Sex.FEMALE);
		for (var way : List.of("WAITING", "DONE", "NO_ANSWER", "CANCEL", "PRESSURE")) {
			var couple = world.couple();
			Person man = couple[0];
			Person woman = couple[1];
			long pairId = world.pair(man, woman);
			var help = "/api/v1/pairs/" + pairId + "/help";
			var outcome = "/api/admin/v1/pairs/" + pairId + "/help";
			var deadline = clock.instant().plus(Duration.ofDays(14));
			clock.advance(Duration.ofDays(13));
			var before = TestWorld.body(man.browser().get("/api/v1/pairs"));

			assertThat(woman.browser().post(help, way.equals("PRESSURE") ? "{\"pressure\":true}" : null)).as(way).hasStatus(HttpStatus.NO_CONTENT);
			assertThat(TestWorld.body(man.browser().get("/api/v1/pairs"))).as(way).isEqualTo(before);
			switch (way) {
				case "DONE" -> manager.browser().post(outcome, "{\"outcome\":\"DONE\"}");
				case "NO_ANSWER" -> {
					for (int call = 0; call < HelpService.MAX_ATTEMPTS; call++) {
						manager.browser().post(outcome, "{\"outcome\":\"NO_ANSWER\"}");
					}
				}
				case "CANCEL" -> woman.browser().delete(help);
				default -> {
					// ждёт звонка менеджера или решения главного менеджера
				}
			}
			assertThat(TestWorld.body(man.browser().get("/api/v1/pairs"))).as(way).isEqualTo(before);
			assertThat(OffsetDateTime.parse(TestWorld.text(woman.browser().get("/api/v1/pairs"), "decideBy")).toInstant()).as(way)
				.isEqualTo(deadline);

			// Срок вышел — пара закрыта у обоих, даже если менеджер ещё не позвонил
			clock.advance(Duration.ofDays(1).plusMinutes(1));
			// Задача по расписанию до пары ещё не дошла, а позвать менеджера уже нельзя — и тому, чья
			// просьба ещё ждёт звонка: она сотрётся вместе с парой. (Кто сообщил о давлении, тому ответ
			// прежний: главный менеджер позвонит.)
			if (!way.equals("PRESSURE")) {
				refused(woman.browser().post(help, null), HttpStatus.CONFLICT, "pair.closed");
			}
			lifecycle.sweep();

			for (var person : couple) {
				assertThat(person.browser().get("/api/v1/pairs")).as(way).bodyJson().extractingPath("$[0].stage").isEqualTo("CLOSED");
			}
			// Просьба о помощи закрывается вместе с парой: советоваться уже не о чем
			assertThat(manager.browser().get("/api/admin/v1/pairs")).as(way)
				.bodyJson()
				.extractingPath("$[?(@.pairId==" + pairId + ")]")
				.asArray()
				.isEmpty();
		}
	}

	/**
	 * Срок пары вышел, а задача по расписанию до неё ещё не дошла: обычно это меньше минуты, после
	 * простоя программы — дольше. В это время пара закрыта для всех одинаково — для двоих, для
	 * менеджера и для главного менеджера, — а закрывает её только задача по расписанию, с причиной
	 * «вышел срок», что бы кто ни нажал. Исключение одно: сообщение о давлении принимается и сейчас,
	 * потому что дело о нём живёт дольше пары.
	 */
	@Test
	void expiredPairIsClosedForEveryoneBeforeSweepReachesIt() {
		var chief = world.chief();
		var manager = world.manager(Sex.FEMALE);
		for (var way : List.of("SWEEP_FIRST", "CHIEF_FIRST")) {
			var couple = world.couple();
			Person man = couple[0];
			Person woman = couple[1];
			long pairId = world.pair(man, woman);
			var pair = "/api/v1/pairs/" + pairId;
			var task = "/api/admin/v1/pairs/" + pairId;
			var mine = "$[?(@.pairId==" + pairId + ")]";
			// Она согласилась обменяться телефонами и позвала менеджера; он пока думает
			assertThat(woman.browser().post(pair + "/phones", "{}")).as(way).hasStatus(HttpStatus.NO_CONTENT);
			assertThat(woman.browser().post(pair + "/help", null)).as(way).hasStatus(HttpStatus.NO_CONTENT);
			assertThat(manager.browser().get("/api/admin/v1/pairs")).as(way).bodyJson().extractingPath(mine).asArray().hasSize(1);
			clock.advance(Duration.ofDays(14).plusMinutes(1));

			// Двое: ни отозвать согласие, ни остановить пару уже нельзя
			refused(woman.browser().delete(pair + "/phones"), HttpStatus.CONFLICT, "pair.not_deciding");
			refused(man.browser().post(pair + "/stop", null), HttpStatus.CONFLICT, "pair.closed");
			// Менеджер: дела нет ни в списке, ни по прямому запросу — телефон не показан, итог звонка не принят
			assertThat(manager.browser().get("/api/admin/v1/pairs")).as(way).bodyJson().extractingPath(mine).asArray().isEmpty();
			refused(manager.browser().get(task), HttpStatus.CONFLICT, "pair.nothing_to_do");
			refused(manager.browser().post(task + "/help", "{\"outcome\":\"NO_ANSWER\"}"), HttpStatus.CONFLICT, "pair.nothing_to_do");
			assertThat(audits("phone.viewed_by_manager", world.profileOf(woman), manager)).as(way).isZero();
			// Сообщение о давлении принимается и сейчас: ей позвонит главный менеджер
			assertThat(woman.browser().post(pair + "/help", "{\"pressure\":true}")).as(way).hasStatus(HttpStatus.NO_CONTENT);
			assertThat(chief.browser().get("/api/admin/v1/pairs")).as(way).bodyJson().extractingPath(mine + ".task").asArray().containsExactly("ESCALATED");
			if (way.equals("CHIEF_FIRST")) {
				// Главный менеджер поговорил с ней раньше, чем задача по расписанию дошла до пары.
				// Пару этим он не закрывает
				assertThat(chief.browser().post(task + "/resolve", "{\"side\":\"FEMALE\",\"resume\":false}")).hasStatus(HttpStatus.NO_CONTENT);
				assertThat(events(pairId, "CLOSED")).isZero();
			}

			lifecycle.sweep();

			// Пару закрыл срок, а не тот, кто нажимал кнопки в эту минуту
			assertThat(closedReason(pairId)).as(way).isEqualTo("EXPIRED");
			assertThat(jdbc.sql("select actor_user_id is null from pair_events where pair_id = :id and type = 'CLOSED'")
				.param("id", pairId)
				.query(Boolean.class)
				.single()).as(way).isTrue();
			assertThat(events(pairId, "AGREEMENT_WITHDRAWN_FEMALE")).as(way).isZero();
			assertThat(events(pairId, "HELP_FEMALE_NO_ANSWER")).as(way).isZero();
			for (var person : couple) {
				assertThat(person.browser().get("/api/v1/pairs")).as(way).bodyJson().extractingPath("$[0].stage").isEqualTo("CLOSED");
				assertThat(notices(person, "pair.closed", pairId)).as(way).isEqualTo(1);
			}
			// Дело о давлении остаётся за главным менеджером, пока он его не разобрал
			assertThat(chief.browser().get("/api/admin/v1/pairs")).as(way)
				.bodyJson()
				.extractingPath(mine)
				.asArray()
				.hasSize(way.equals("CHIEF_FIRST") ? 0 : 1);
		}
	}

	/**
	 * Дело о давлении живёт дольше пары. Пару может закрыть срок или второй человек: отказать ему в
	 * «Остановить» нельзя — отказ выдал бы сообщение. Но человеку обещан звонок главного менеджера, и
	 * дело остаётся у него, пока разговор не состоялся.
	 */
	@Test
	void pressureCaseOutlivesPair() {
		var chief = world.chief();
		var womenManager = world.manager(Sex.FEMALE);
		for (var way : List.of("DEADLINE", "STOP")) {
			var couple = world.couple();
			Person man = couple[0];
			Person woman = couple[1];
			long pairId = world.pair(man, woman);
			var mine = "$[?(@.pairId==" + pairId + ")]";
			var resolve = "/api/admin/v1/pairs/" + pairId + "/resolve";
			clock.advance(Duration.ofDays(13));
			woman.browser().post("/api/v1/pairs/" + pairId + "/help", "{\"pressure\":true}");

			if (way.equals("DEADLINE")) {
				clock.advance(Duration.ofDays(1).plusMinutes(1));
				// Срок вышел, задача по расписанию до пары ещё не дошла. Для главного менеджера пара уже
				// закрыта: срока в деле нет, и вернуть её двоим нельзя
				var early = chief.browser().get("/api/admin/v1/pairs");
				assertThat(early).bodyJson().extractingPath(mine + ".stage").asArray().containsExactly("CLOSED");
				assertThat(early).bodyJson().extractingPath(mine + ".decideBy").asArray().containsOnlyNulls();
				refused(chief.browser().post(resolve, "{\"side\":\"FEMALE\",\"resume\":true}"), HttpStatus.CONFLICT, "pair.closed");
				lifecycle.sweep();
			}
			else {
				assertThat(man.browser().post("/api/v1/pairs/" + pairId + "/stop", null)).hasStatus(HttpStatus.NO_CONTENT);
			}

			// Пара закрыта у обоих, как любая другая
			var his = man.browser().get("/api/v1/pairs");
			assertThat(his).as(way).bodyJson().extractingPath("$[0].stage").isEqualTo("CLOSED");
			assertThat(his).as(way).bodyJson().extractingPath("$[0].pressureReported").isEqualTo(false);
			var hers = woman.browser().get("/api/v1/pairs");
			assertThat(hers).as(way).bodyJson().extractingPath("$[0].stage").isEqualTo("CLOSED");
			// Ей сайт по-прежнему говорит: главный менеджер позвонит
			assertThat(hers).as(way).bodyJson().extractingPath("$[0].pressureReported").isEqualTo(true);
			var reason = way.equals("DEADLINE") ? "EXPIRED" : "STOPPED";
			assertThat(closedReason(pairId)).as(way).isEqualTo(reason);
			// Дело осталось у главного менеджера: он видит, что пара уже закрыта, и открывает телефон
			var tasks = chief.browser().get("/api/admin/v1/pairs");
			assertThat(tasks).as(way).bodyJson().extractingPath(mine + ".task").asArray().containsExactly("ESCALATED");
			assertThat(tasks).as(way).bodyJson().extractingPath(mine + ".stage").asArray().containsExactly("CLOSED");
			assertThat(tasks).as(way).bodyJson().extractingPath(mine + ".side").asArray().containsExactly("FEMALE");
			assertThat(tasks).as(way).bodyJson().extractingPath(mine + ".decideBy").asArray().containsOnlyNulls();
			assertThat(chief.browser().get("/api/admin/v1/pairs/" + pairId + "?side=FEMALE")).as(way)
				.hasStatusOk()
				.bodyJson()
				.extractingPath("$.phone")
				.isEqualTo(woman.phone());
			assertThat(womenManager.browser().get("/api/admin/v1/pairs")).as(way).bodyJson().extractingPath(mine).asArray().isEmpty();
			// Возвращать уже нечего
			refused(chief.browser().post(resolve, "{\"side\":\"FEMALE\",\"resume\":true}"), HttpStatus.CONFLICT, "pair.closed");
			assertThat(woman.browser().get("/api/v1/pairs")).as(way).bodyJson().extractingPath("$[0].pressureReported").isEqualTo(true);

			// Главный менеджер поговорил с ней
			assertThat(chief.browser().post(resolve, "{\"side\":\"FEMALE\",\"resume\":false}")).as(way).hasStatus(HttpStatus.NO_CONTENT);

			assertThat(chief.browser().get("/api/admin/v1/pairs")).as(way).bodyJson().extractingPath(mine).asArray().isEmpty();
			assertThat(woman.browser().get("/api/v1/pairs")).as(way).bodyJson().extractingPath("$[0].pressureReported").isEqualTo(false);
			// Пара закрыта один раз: причина прежняя, второго сообщения людям нет
			assertThat(closedReason(pairId)).as(way).isEqualTo(reason);
			for (var person : couple) {
				assertThat(notices(person, "pair.closed", pairId)).as(way).isEqualTo(1);
			}
		}
	}

	/**
	 * Анкета удалена. Сообщение о давлении самого человека снимается: звонить больше некому. Сообщение
	 * второго человека остаётся — ему главный менеджер всё равно позвонит.
	 */
	@Test
	void deletedProfileTakesOnlyOwnPressureReport() {
		var chief = world.chief();
		var reporterLeaves = world.couple();
		long first = world.pair(reporterLeaves[0], reporterLeaves[1]);
		reporterLeaves[1].browser().post("/api/v1/pairs/" + first + "/help", "{\"pressure\":true}");
		assertThat(chief.browser().get("/api/admin/v1/pairs")).bodyJson().extractingPath("$[?(@.pairId==" + first + ")]").asArray().hasSize(1);

		assertThat(reporterLeaves[1].browser().delete("/api/v1/consents/PROFILE")).hasStatus(HttpStatus.NO_CONTENT);

		assertThat(chief.browser().get("/api/admin/v1/pairs")).bodyJson().extractingPath("$[?(@.pairId==" + first + ")]").asArray().isEmpty();

		var otherLeaves = world.couple();
		Person woman = otherLeaves[1];
		long second = world.pair(otherLeaves[0], woman);
		var mine = "$[?(@.pairId==" + second + ")]";
		woman.browser().post("/api/v1/pairs/" + second + "/help", "{\"pressure\":true}");

		assertThat(otherLeaves[0].browser().delete("/api/v1/consents/PROFILE")).hasStatus(HttpStatus.NO_CONTENT);

		var tasks = chief.browser().get("/api/admin/v1/pairs");
		assertThat(tasks).bodyJson().extractingPath(mine + ".side").asArray().containsExactly("FEMALE");
		assertThat(tasks).bodyJson().extractingPath(mine + ".stage").asArray().containsExactly("CLOSED");
		// Анкеты второго человека уже нет, а дело открывается: имя и телефон той, кому нужно позвонить
		var detail = chief.browser().get("/api/admin/v1/pairs/" + second + "?side=FEMALE");
		assertThat(detail).hasStatusOk().bodyJson().extractingPath("$.phone").isEqualTo(woman.phone());
		assertThat(detail).bodyJson().extractingPath("$.name").isEqualTo("Айжана");
		assertThat(chief.browser().post("/api/admin/v1/pairs/" + second + "/resolve", "{\"side\":\"FEMALE\",\"resume\":false}"))
			.hasStatus(HttpStatus.NO_CONTENT);
		assertThat(chief.browser().get("/api/admin/v1/pairs")).bodyJson().extractingPath(mine).asArray().isEmpty();
	}

	/**
	 * О давлении сообщили оба: у главного менеджера два дела — по каждому человеку, и решает он их по
	 * одному. Каждый видит только своё сообщение. Обычная просьба о помощи, которая была до сообщения,
	 * заменяется им. Менеджер, который ведёт обычную просьбу, о чужом сообщении не знает.
	 */
	@Test
	void bothMayReportPressureAndEachCaseIsResolvedSeparately() {
		var couple = world.couple();
		Person man = couple[0];
		Person woman = couple[1];
		long pairId = world.pair(man, woman);
		var chief = world.chief();
		var menManager = world.manager(Sex.MALE);
		var mine = "$[?(@.pairId==" + pairId + ")]";
		var resolve = "/api/admin/v1/pairs/" + pairId + "/resolve";
		var phones = "/api/v1/pairs/" + pairId + "/phones";
		man.browser().post("/api/v1/pairs/" + pairId + "/help", null);
		woman.browser().post("/api/v1/pairs/" + pairId + "/help", "{\"pressure\":true}");

		// Он по-прежнему ждёт обычной помощи. Его менеджер видит просьбу и обычную пару: о том, что
		// девушка сообщила о давлении, знает только главный менеджер
		var hisTask = menManager.browser().get("/api/admin/v1/pairs");
		assertThat(hisTask).bodyJson().extractingPath(mine + ".task").asArray().containsExactly("HELP");
		assertThat(hisTask).bodyJson().extractingPath(mine + ".stage").asArray().containsExactly("MUTUAL");
		assertThat(TestWorld.body(hisTask)).doesNotContain("ESCALATED");
		var hisDetail = menManager.browser().get("/api/admin/v1/pairs/" + pairId);
		assertThat(hisDetail).hasStatusOk().bodyJson().extractingPath("$.task.stage").isEqualTo("MUTUAL");
		assertThat(TestWorld.body(hisDetail)).doesNotContain("ESCALATED");
		assertThat(man.browser().get("/api/v1/pairs")).bodyJson().extractingPath("$[0].stage").isEqualTo("MUTUAL");

		assertThat(man.browser().post("/api/v1/pairs/" + pairId + "/help", "{\"pressure\":true}")).hasStatus(HttpStatus.NO_CONTENT);

		assertThat(man.browser().get("/api/v1/pairs")).bodyJson().extractingPath("$[0].stage").isEqualTo("ESCALATED");
		assertThat(man.browser().get("/api/v1/pairs")).bodyJson().extractingPath("$[0].helpAsked").isEqualTo(false);
		assertThat(menManager.browser().get("/api/admin/v1/pairs")).bodyJson().extractingPath(mine).asArray().isEmpty();
		assertThat(chief.browser().get("/api/admin/v1/pairs")).bodyJson()
			.extractingPath(mine + ".task")
			.asArray()
			.containsExactly("ESCALATED", "ESCALATED");
		// Сообщение о давлении сам человек не отменяет
		assertThat(man.browser().delete("/api/v1/pairs/" + pairId + "/help")).hasStatus(HttpStatus.NO_CONTENT);
		assertThat(man.browser().get("/api/v1/pairs")).bodyJson().extractingPath("$[0].stage").isEqualTo("ESCALATED");

		// Главный менеджер поговорил с ней и вернул пару. С ним он ещё не говорил: его дело остаётся
		assertThat(chief.browser().post(resolve, "{\"side\":\"FEMALE\",\"resume\":true}")).hasStatus(HttpStatus.NO_CONTENT);

		assertThat(woman.browser().get("/api/v1/pairs")).bodyJson().extractingPath("$[0].stage").isEqualTo("MUTUAL");
		assertThat(man.browser().get("/api/v1/pairs")).bodyJson().extractingPath("$[0].stage").isEqualTo("ESCALATED");
		assertThat(chief.browser().get("/api/admin/v1/pairs")).bodyJson().extractingPath(mine + ".side").asArray().containsExactly("MALE");
		// Пока его дело не разобрано, телефоны не открываются
		assertThat(woman.browser().post(phones, null)).hasStatus(HttpStatus.NO_CONTENT);
		assertThat(woman.browser().get("/api/v1/pairs")).bodyJson().extractingPath("$[0].phone").isNull();

		assertThat(chief.browser().post(resolve, "{\"side\":\"MALE\",\"resume\":true}")).hasStatus(HttpStatus.NO_CONTENT);

		for (var person : couple) {
			assertThat(person.browser().get("/api/v1/pairs")).bodyJson().extractingPath("$[0].stage").isEqualTo("MUTUAL");
		}
		assertThat(chief.browser().get("/api/admin/v1/pairs")).bodyJson().extractingPath(mine).asArray().isEmpty();
		// Дальше двое решают сами: её согласие осталось, его — нужно дать заново
		assertThat(man.browser().post(phones, null)).hasStatus(HttpStatus.NO_CONTENT);
		assertThat(woman.browser().get("/api/v1/pairs")).bodyJson().extractingPath("$[0].phone").isEqualTo(man.phone());
	}

	/**
	 * О давлении сообщили оба, главный менеджер поговорил с одним и закрыл пару. Сообщение второго при
	 * этом не пропадает: ему главный менеджер тоже должен позвонить.
	 */
	@Test
	void closingPairKeepsOtherPersonsPressureCase() {
		var couple = world.couple();
		Person man = couple[0];
		Person woman = couple[1];
		long pairId = world.pair(man, woman);
		var chief = world.chief();
		var mine = "$[?(@.pairId==" + pairId + ")]";
		var resolve = "/api/admin/v1/pairs/" + pairId + "/resolve";
		for (var person : couple) {
			person.browser().post("/api/v1/pairs/" + pairId + "/help", "{\"pressure\":true}");
		}

		assertThat(chief.browser().post(resolve, "{\"side\":\"FEMALE\",\"resume\":false}")).hasStatus(HttpStatus.NO_CONTENT);

		for (var person : couple) {
			assertThat(person.browser().get("/api/v1/pairs")).bodyJson().extractingPath("$[0].stage").isEqualTo("CLOSED");
		}
		var tasks = chief.browser().get("/api/admin/v1/pairs");
		assertThat(tasks).bodyJson().extractingPath(mine + ".side").asArray().containsExactly("MALE");
		assertThat(tasks).bodyJson().extractingPath(mine + ".stage").asArray().containsExactly("CLOSED");
		assertThat(man.browser().get("/api/v1/pairs")).bodyJson().extractingPath("$[0].pressureReported").isEqualTo(true);
		assertThat(woman.browser().get("/api/v1/pairs")).bodyJson().extractingPath("$[0].pressureReported").isEqualTo(false);

		assertThat(chief.browser().post(resolve, "{\"side\":\"MALE\",\"resume\":false}")).hasStatus(HttpStatus.NO_CONTENT);
		assertThat(chief.browser().get("/api/admin/v1/pairs")).bodyJson().extractingPath(mine).asArray().isEmpty();
	}

	/**
	 * Вернув пару, главный менеджер закрывает дело: прежнее сообщение о давлении забыто. Если позже о
	 * давлении сообщит второй человек, первый этого не увидит, а у главного менеджера будет одно дело —
	 * по тому, кто сообщил сейчас.
	 */
	@Test
	void returnedPairForgetsEarlierPressureReport() {
		var couple = world.couple();
		Person man = couple[0];
		Person woman = couple[1];
		long pairId = world.pair(man, woman);
		var mine = "$[?(@.pairId==" + pairId + ")]";
		woman.browser().post("/api/v1/pairs/" + pairId + "/help", "{\"pressure\":true}");
		world.chief().browser().post("/api/admin/v1/pairs/" + pairId + "/resolve", "{\"side\":\"FEMALE\",\"resume\":true}");

		assertThat(man.browser().post("/api/v1/pairs/" + pairId + "/help", "{\"pressure\":true}")).hasStatus(HttpStatus.NO_CONTENT);

		assertThat(man.browser().get("/api/v1/pairs")).bodyJson().extractingPath("$[0].stage").isEqualTo("ESCALATED");
		// Для неё пара выглядит обычной: о его сообщении она не знает, а её собственное уже разобрано
		assertThat(woman.browser().get("/api/v1/pairs")).bodyJson().extractingPath("$[0].stage").isEqualTo("MUTUAL");
		assertThat(woman.browser().post("/api/v1/pairs/" + pairId + "/phones", null)).hasStatus(HttpStatus.NO_CONTENT);
		assertThat(world.chief().browser().get("/api/admin/v1/pairs")).bodyJson().extractingPath(mine + ".side").asArray().containsExactly("MALE");
	}

	/** Двое отметили сватовство — просьбы о помощи снимаются: менеджеру звонить уже незачем. */
	@Test
	void engagementClosesHelpRequests() {
		var couple = world.couple();
		Person man = couple[0];
		Person woman = couple[1];
		long pairId = world.introduced(man, woman);
		var mine = "$[?(@.pairId==" + pairId + ")]";
		man.browser().post("/api/v1/pairs/" + pairId + "/help", null);
		woman.browser().post("/api/v1/pairs/" + pairId + "/help", null);
		assertThat(world.chief().browser().get("/api/admin/v1/pairs")).bodyJson().extractingPath(mine).asArray().hasSize(2);

		man.browser().post("/api/v1/pairs/" + pairId + "/engaged", null);
		assertThat(woman.browser().post("/api/v1/pairs/" + pairId + "/engaged", null)).hasStatus(HttpStatus.NO_CONTENT);

		assertThat(woman.browser().get("/api/v1/pairs")).bodyJson().extractingPath("$[0].stage").isEqualTo("ENGAGED");
		assertThat(world.chief().browser().get("/api/admin/v1/pairs")).bodyJson().extractingPath(mine).asArray().isEmpty();
	}

	/** Заметка менеджера о звонке — свободный текст о человеке. Вместе с анкетой стирается и она. */
	@Test
	void managerNoteIsErasedWithProfile() {
		var couple = world.couple();
		Person woman = couple[1];
		long pairId = world.pair(couple[0], woman);
		woman.browser().post("/api/v1/pairs/" + pairId + "/help", null);
		world.manager(Sex.FEMALE).browser().post("/api/admin/v1/pairs/" + pairId + "/help", "{\"outcome\":\"DONE\",\"note\":\"сомневается из-за переезда\"}");
		assertThat(notes(pairId)).isEqualTo(1);

		assertThat(woman.browser().delete("/api/v1/consents/PROFILE")).hasStatus(HttpStatus.NO_CONTENT);

		assertThat(notes(pairId)).isZero();
	}

	/** Помощь можно позвать и после обмена телефонами. В закрытой паре звать некого. */
	@Test
	void helpAfterIntroductionAndNotInClosedPair() {
		var couple = world.couple();
		Person man = couple[0];
		Person woman = couple[1];
		long pairId = world.introduced(man, woman);
		var womenManager = world.manager(Sex.FEMALE);
		var mine = "$[?(@.pairId==" + pairId + ")]";

		assertThat(woman.browser().post("/api/v1/pairs/" + pairId + "/help", null)).hasStatus(HttpStatus.NO_CONTENT);
		assertThat(womenManager.browser().get("/api/admin/v1/pairs")).bodyJson().extractingPath(mine + ".task").asArray().containsExactly("HELP");
		// Когда телефоны открыты, «давление» менеджер уже не записывает: пару закрывает сам человек
		refused(womenManager.browser().post("/api/admin/v1/pairs/" + pairId + "/help", "{\"outcome\":\"PRESSURE\"}"), HttpStatus.CONFLICT,
				"pair.not_deciding");
		assertThat(man.browser().get("/api/v1/pairs")).bodyJson().extractingPath("$[0].phone").isEqualTo(woman.phone());

		assertThat(woman.browser().post("/api/v1/pairs/" + pairId + "/stop", null)).hasStatus(HttpStatus.NO_CONTENT);

		// Пара закрыта — просьба снята вместе с ней
		assertThat(womenManager.browser().get("/api/admin/v1/pairs")).bodyJson().extractingPath(mine).asArray().isEmpty();
		refused(woman.browser().post("/api/v1/pairs/" + pairId + "/help", null), HttpStatus.CONFLICT, "pair.closed");
		refused(womenManager.browser().get("/api/admin/v1/pairs/" + pairId), HttpStatus.CONFLICT, "pair.nothing_to_do");
	}

	private OffsetDateTime helpAskedAt(long pairId) {
		return jdbc.sql("select female_help_at from pairs where id = :id").param("id", pairId).query(OffsetDateTime.class).single();
	}

	private long events(long pairId, String type) {
		return jdbc.sql("select count(*) from pair_events where pair_id = :id and type = :type")
			.param("id", pairId)
			.param("type", type)
			.query(Long.class)
			.single();
	}

	private String closedReason(long pairId) {
		return jdbc.sql("select closed_reason from pairs where id = :id").param("id", pairId).query(String.class).single();
	}

	private long audits(String action, long pairId, Person actor) {
		return jdbc.sql("select count(*) from audit_log where action = :action and subject_id = :pair and actor_id = :actor")
			.param("action", action)
			.param("pair", pairId)
			.param("actor", actor.userId())
			.query(Long.class)
			.single();
	}

	private long notes(long pairId) {
		return jdbc.sql("select count(*) from pair_events where pair_id = :id and note is not null").param("id", pairId).query(Long.class).single();
	}

	private long notices(Person person, String code, long pairId) {
		return jdbc.sql("select count(*) from notifications where user_id = :user and code = :code and subject = :pair")
			.param("user", person.userId())
			.param("code", code)
			.param("pair", pairId)
			.query(Long.class)
			.single();
	}

	private static void refused(MvcTestResult result, HttpStatus status, String code) {
		assertThat(result).hasStatus(status).bodyJson().extractingPath("$.code").isEqualTo(code);
	}

}
