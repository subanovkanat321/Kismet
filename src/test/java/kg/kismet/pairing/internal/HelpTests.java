package kg.kismet.pairing.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.OffsetDateTime;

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

	/** Срок звонка по просьбе — 24 часа; «просрочено» в списке дел и в показателях считается одинаково. */
	@Test
	void helpIsOverdueAfter24Hours() {
		// Просьбы, оставшиеся от других тестов, пусть выйдут из срока заранее: дальше считаем только свою
		clock.advance(Duration.ofHours(25));
		var couple = world.couple();
		long pairId = world.pair(couple[0], couple[1]);
		var manager = world.manager(Sex.FEMALE);
		var mine = "$[?(@.pairId==" + pairId + ")]";
		couple[1].browser().post("/api/v1/pairs/" + pairId + "/help", null);
		long before = TestWorld.number(world.chief().browser().get("/api/admin/v1/metrics"), "helpOverdue");

		clock.advance(Duration.ofHours(24).minusMinutes(1));
		assertThat(manager.browser().get("/api/admin/v1/pairs")).bodyJson().extractingPath(mine + ".overdue").asArray().containsExactly(false);
		assertThat(TestWorld.number(world.chief().browser().get("/api/admin/v1/metrics"), "helpOverdue")).isEqualTo(before);

		clock.advance(Duration.ofMinutes(2));
		assertThat(manager.browser().get("/api/admin/v1/pairs")).bodyJson().extractingPath(mine + ".overdue").asArray().containsExactly(true);
		assertThat(TestWorld.number(world.chief().browser().get("/api/admin/v1/metrics"), "helpOverdue")).isEqualTo(before + 1);
	}

	/**
	 * Менеджер услышал на звонке, что на человека давят: дело уходит главному менеджеру, согласие
	 * человека снимается, телефоны не открываются. Вернуть пару или закрыть её может только главный.
	 */
	@Test
	void pressureHeardByManagerGoesToChiefAndPhoneIsNotShared() {
		var couple = world.couple();
		Person man = couple[0];
		Person woman = couple[1];
		long pairId = world.pair(man, woman);
		var womenManager = world.manager(Sex.FEMALE);
		var mine = "$[?(@.pairId==" + pairId + ")]";
		woman.browser().post("/api/v1/pairs/" + pairId + "/phones", null);
		woman.browser().post("/api/v1/pairs/" + pairId + "/help", null);

		assertThat(womenManager.browser().post("/api/admin/v1/pairs/" + pairId + "/help", "{\"outcome\":\"PRESSURE\"}"))
			.hasStatus(HttpStatus.NO_CONTENT);

		// Её согласие снято: его согласия теперь мало
		assertThat(man.browser().post("/api/v1/pairs/" + pairId + "/phones", null)).hasStatus(HttpStatus.NO_CONTENT);
		assertThat(man.browser().get("/api/v1/pairs")).bodyJson().extractingPath("$[0].phone").isNull();
		assertThat(man.browser().get("/api/v1/pairs")).bodyJson().extractingPath("$[0].stage").isEqualTo("MUTUAL");
		assertThat(woman.browser().get("/api/v1/pairs")).bodyJson().extractingPath("$[0].stage").isEqualTo("ESCALATED");
		// У менеджера дела больше нет, и решить пару он не может
		assertThat(womenManager.browser().get("/api/admin/v1/pairs")).bodyJson().extractingPath(mine).asArray().isEmpty();
		refused(womenManager.browser().post("/api/admin/v1/pairs/" + pairId + "/help", "{\"outcome\":\"DONE\"}"), HttpStatus.CONFLICT,
				"pair.nothing_to_do");
		assertThat(womenManager.browser().post("/api/admin/v1/pairs/" + pairId + "/resolve", "{\"resume\":true}"))
			.hasStatus(HttpStatus.FORBIDDEN);
		var chief = world.chief();
		assertThat(chief.browser().get("/api/admin/v1/pairs")).bodyJson().extractingPath(mine + ".task").asArray().containsExactly("ESCALATED");
		// Итог звонка по делу о давлении не записывается: его закрывает решение
		refused(chief.browser().post("/api/admin/v1/pairs/" + pairId + "/help", "{\"side\":\"FEMALE\",\"outcome\":\"DONE\"}"),
				HttpStatus.CONFLICT, "pair.nothing_to_do");

		assertThat(chief.browser().post("/api/admin/v1/pairs/" + pairId + "/resolve", "{\"resume\":false}")).hasStatus(HttpStatus.NO_CONTENT);

		var his = man.browser().get("/api/v1/pairs");
		assertThat(his).bodyJson().extractingPath("$[0].stage").isEqualTo("CLOSED");
		assertThat(TestWorld.body(his)).doesNotContain("PRESSURE").doesNotContain("Айжана");
		assertThat(jdbc.sql("select closed_reason from pairs where id = :id").param("id", pairId).query(String.class).single())
			.isEqualTo("PRESSURE");
		assertThat(chief.browser().get("/api/admin/v1/pairs")).bodyJson().extractingPath(mine).asArray().isEmpty();
		refused(chief.browser().post("/api/admin/v1/pairs/" + pairId + "/resolve", "{\"resume\":true}"), HttpStatus.NOT_FOUND,
				"pair.not_found");
	}

	/**
	 * Главный менеджер вернул пару: у двоих новый срок на решение. Старый вышел, пока дело разбирали, —
	 * с ним пара закрылась бы в ту же минуту. Пока дело у главного, пара по сроку не закрывается, а
	 * второй человек не видит ни давления, ни прошедшей даты.
	 */
	@Test
	void chiefReturnsPairWithFreshDeadline() {
		var couple = world.couple();
		Person man = couple[0];
		Person woman = couple[1];
		long pairId = world.pair(man, woman);
		clock.advance(Duration.ofDays(13));
		woman.browser().post("/api/v1/pairs/" + pairId + "/help", "{\"pressure\":true}");

		// срок решения (14 дней) выходит, пока дело у главного менеджера
		clock.advance(Duration.ofDays(4));
		lifecycle.sweep();

		var his = man.browser().get("/api/v1/pairs");
		assertThat(his).bodyJson().extractingPath("$[0].stage").isEqualTo("MUTUAL");
		assertThat(his).bodyJson().extractingPath("$[0].decideBy").isNull();
		// дело о давлении просрочено: главный менеджер должен был позвонить за 24 часа
		assertThat(world.chief().browser().get("/api/admin/v1/pairs")).bodyJson()
			.extractingPath("$[?(@.pairId==" + pairId + ")].overdue")
			.asArray()
			.containsExactly(true);

		// и в показателях оно считается так же, как в списке дел
		long overdue = TestWorld.number(world.chief().browser().get("/api/admin/v1/metrics"), "helpOverdue");

		assertThat(world.chief().browser().post("/api/admin/v1/pairs/" + pairId + "/resolve", "{\"resume\":true}"))
			.hasStatus(HttpStatus.NO_CONTENT);

		assertThat(TestWorld.number(world.chief().browser().get("/api/admin/v1/metrics"), "helpOverdue")).isEqualTo(overdue - 1);
		for (var person : couple) {
			var view = person.browser().get("/api/v1/pairs");
			assertThat(view).bodyJson().extractingPath("$[0].stage").isEqualTo("MUTUAL");
			assertThat(OffsetDateTime.parse(TestWorld.text(view, "decideBy")).toInstant()).isEqualTo(clock.instant().plus(Duration.ofDays(14)));
		}
		assertThat(jdbc.sql("select count(*) from audit_log where action = 'pair.escalation_resumed' and subject_id = :pair and actor_id = :chief")
			.param("pair", pairId)
			.param("chief", world.chief().userId())
			.query(Long.class)
			.single()).isEqualTo(1);
		assertThat(world.chief().browser().get("/api/admin/v1/pairs")).bodyJson().extractingPath("$[?(@.pairId==" + pairId + ")]").asArray().isEmpty();
		// срок снова идёт: через 14 дней пара закрывается
		clock.advance(Duration.ofDays(14).plusMinutes(1));
		lifecycle.sweep();
		assertThat(man.browser().get("/api/v1/pairs")).bodyJson().extractingPath("$[0].stage").isEqualTo("CLOSED");
	}

	/**
	 * О давлении сообщили оба: у главного менеджера два дела — по каждому человеку. Каждый видит только
	 * своё сообщение. Обычная просьба о помощи, которая была до сообщения, заменяется им.
	 */
	@Test
	void bothMayReportPressureAndEachSeesOnlyOwnReport() {
		var couple = world.couple();
		Person man = couple[0];
		Person woman = couple[1];
		long pairId = world.pair(man, woman);
		var mine = "$[?(@.pairId==" + pairId + ")]";
		man.browser().post("/api/v1/pairs/" + pairId + "/help", null);
		woman.browser().post("/api/v1/pairs/" + pairId + "/help", "{\"pressure\":true}");

		// Он по-прежнему ждёт обычной помощи: его менеджер видит просьбу, а не давление
		assertThat(world.manager(Sex.MALE).browser().get("/api/admin/v1/pairs")).bodyJson().extractingPath(mine + ".task").asArray().containsExactly("HELP");
		assertThat(man.browser().get("/api/v1/pairs")).bodyJson().extractingPath("$[0].stage").isEqualTo("MUTUAL");

		assertThat(man.browser().post("/api/v1/pairs/" + pairId + "/help", "{\"pressure\":true}")).hasStatus(HttpStatus.NO_CONTENT);

		assertThat(man.browser().get("/api/v1/pairs")).bodyJson().extractingPath("$[0].stage").isEqualTo("ESCALATED");
		assertThat(man.browser().get("/api/v1/pairs")).bodyJson().extractingPath("$[0].helpAsked").isEqualTo(false);
		assertThat(world.manager(Sex.MALE).browser().get("/api/admin/v1/pairs")).bodyJson().extractingPath(mine).asArray().isEmpty();
		assertThat(world.chief().browser().get("/api/admin/v1/pairs")).bodyJson()
			.extractingPath(mine + ".task")
			.asArray()
			.containsExactly("ESCALATED", "ESCALATED");
		// Сообщение о давлении сам человек не отменяет
		assertThat(man.browser().delete("/api/v1/pairs/" + pairId + "/help")).hasStatus(HttpStatus.NO_CONTENT);
		assertThat(man.browser().get("/api/v1/pairs")).bodyJson().extractingPath("$[0].stage").isEqualTo("ESCALATED");

		assertThat(world.chief().browser().post("/api/admin/v1/pairs/" + pairId + "/resolve", "{\"resume\":true}"))
			.hasStatus(HttpStatus.NO_CONTENT);
		for (var person : couple) {
			assertThat(person.browser().get("/api/v1/pairs")).bodyJson().extractingPath("$[0].stage").isEqualTo("MUTUAL");
		}
		assertThat(world.chief().browser().get("/api/admin/v1/pairs")).bodyJson().extractingPath(mine).asArray().isEmpty();
	}

	/**
	 * Вернув пару, главный менеджер закрывает дело целиком: прежнее сообщение о давлении забыто. Если
	 * позже о давлении сообщит второй человек, первый этого не увидит, а у главного менеджера будет
	 * одно дело — по тому, кто сообщил сейчас.
	 */
	@Test
	void returnedPairForgetsEarlierPressureReport() {
		var couple = world.couple();
		Person man = couple[0];
		Person woman = couple[1];
		long pairId = world.pair(man, woman);
		var mine = "$[?(@.pairId==" + pairId + ")]";
		woman.browser().post("/api/v1/pairs/" + pairId + "/help", "{\"pressure\":true}");
		world.chief().browser().post("/api/admin/v1/pairs/" + pairId + "/resolve", "{\"resume\":true}");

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
