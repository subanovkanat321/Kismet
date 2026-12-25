package kg.kismet.profile.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

import kg.kismet.IntegrationTest;
import kg.kismet.MutableClock;
import kg.kismet.TestClient;
import kg.kismet.TestWorld;
import kg.kismet.shared.Sex;

@IntegrationTest
class ReviewTests {

	@Autowired
	TestWorld world;

	@Autowired
	MutableClock clock;

	@Autowired
	JdbcClient jdbc;

	@Autowired
	TransactionTemplate transactions;

	@Test
	void managerSeesOnlyOwnSexAndDeadline() {
		var woman = world.submitted(Sex.FEMALE, 2);
		var man = world.submitted(Sex.MALE, 2);
		long womanId = world.profileOf(woman);
		long manId = world.profileOf(man);
		var womenManager = world.manager(Sex.FEMALE);

		var queue = assertThat(womenManager.browser().get("/api/admin/v1/reviews")).hasStatusOk().bodyJson();
		queue.extractingPath("$[*].id").asArray().contains((int) womanId).doesNotContain((int) manId);
		queue.extractingPath("$[?(@.id==" + womanId + ")].overdue").asArray().containsExactly(false);
		assertThat(womenManager.browser().get("/api/admin/v1/reviews/" + manId)).hasStatus(HttpStatus.NOT_FOUND);
		assertThat(womenManager.browser().post("/api/admin/v1/reviews/" + manId + "/approve", null))
			.hasStatus(HttpStatus.NOT_FOUND);
		assertThat(world.chief().browser().get("/api/admin/v1/reviews")).bodyJson()
			.extractingPath("$[*].id")
			.asArray()
			.contains((int) womanId, (int) manId);

		clock.advance(Duration.ofHours(25));
		assertThat(womenManager.browser().get("/api/admin/v1/reviews")).bodyJson()
			.extractingPath("$[?(@.id==" + womanId + ")].overdue")
			.asArray()
			.containsExactly(true);
		// участнику панель закрыта
		assertThat(woman.browser().get("/api/admin/v1/reviews")).hasStatus(HttpStatus.FORBIDDEN);
	}

	@Test
	void returnedProfileIsFixedAndApproved() {
		var person = world.submitted(Sex.FEMALE, 2);
		long id = world.profileOf(person);
		var manager = world.manager(Sex.FEMALE);

		assertThat(manager.browser().post("/api/admin/v1/reviews/" + id + "/return", "{\"reason\":\" \"}"))
			.hasStatus(HttpStatus.UNPROCESSABLE_CONTENT);
		assertThat(manager.browser().post("/api/admin/v1/reviews/" + id + "/return", "{\"reason\":\"Фото не подходит\"}"))
			.hasStatus(HttpStatus.NO_CONTENT);
		var returned = assertThat(person.browser().get("/api/v1/profiles/" + id)).bodyJson();
		returned.extractingPath("$.status").isEqualTo("RETURNED");
		returned.extractingPath("$.returnReason").isEqualTo("Фото не подходит");
		// вернуть или одобрить второй раз нельзя: анкета уже не на проверке
		assertThat(manager.browser().post("/api/admin/v1/reviews/" + id + "/approve", null)).hasStatus(HttpStatus.CONFLICT)
			.bodyJson()
			.extractingPath("$.code")
			.isEqualTo("review.not_pending");
		assertThat(manager.browser().post("/api/admin/v1/reviews/" + id + "/return", "{\"reason\":\"И ещё кое-что\"}"))
			.hasStatus(HttpStatus.CONFLICT)
			.bodyJson()
			.extractingPath("$.code")
			.isEqualTo("review.not_pending");
		assertThat(person.browser().get("/api/v1/profiles/" + id)).bodyJson().extractingPath("$.returnReason").isEqualTo("Фото не подходит");
		// ...и отметить звонок по ней тоже нельзя: анкета у человека, звонить пока незачем
		assertThat(manager.browser().post("/api/admin/v1/reviews/" + id + "/phone/confirm", TestWorld.called(person.phone())))
			.hasStatus(HttpStatus.CONFLICT)
			.bodyJson()
			.extractingPath("$.code")
			.isEqualTo("review.not_pending");

		assertThat(person.browser().post("/api/v1/profiles/" + id + "/submit", null)).hasStatusOk();
		// Отказ выше ничего не отметил: номер всё ещё не подтверждён
		assertThat(manager.browser().post("/api/admin/v1/reviews/" + id + "/approve", null)).hasStatus(HttpStatus.CONFLICT)
			.bodyJson()
			.extractingPath("$.code")
			.isEqualTo("review.phone_not_confirmed");
		world.approveByPhone(manager.browser(), id);
		assertThat(person.browser().get("/api/v1/profiles/" + id)).bodyJson().extractingPath("$.status").isEqualTo("APPROVED");

		// После одобрения пол и дату рождения человек сам не меняет
		assertThat(person.browser().put("/api/v1/profiles/" + id, TestWorld.fullProfileJson(Sex.MALE)))
			.hasStatus(HttpStatus.CONFLICT)
			.bodyJson()
			.extractingPath("$.code")
			.isEqualTo("profile.locked_field");
		assertThat(person.browser().put("/api/v1/profiles/" + id + "/hidden", "{\"hidden\":true}")).hasStatusOk()
			.bodyJson()
			.extractingPath("$.hidden")
			.isEqualTo(true);
	}

	/**
	 * Перед одобрением менеджер звонит по номеру из аккаунта. Номер открывается только у анкеты на
	 * проверке и только тому, кто её ведёт; каждое открытие остаётся в журнале. Пока нет отметки
	 * «номер подтверждён», анкету не одобрит и главный менеджер.
	 */
	@Test
	void phoneIsConfirmedByCallBeforeApproval() {
		var person = world.submitted(Sex.FEMALE, 2);
		long id = world.profileOf(person);
		var manager = world.manager(Sex.FEMALE);
		var otherManager = world.manager(Sex.MALE);
		String review = "/api/admin/v1/reviews/" + id;

		// В самой анкете номера нет — только то, что он ещё не подтверждён. Статус нужен экрану:
		// блок «Звонок» с просьбой позвонить он показывает только у анкеты на проверке
		var detail = manager.browser().get(review);
		assertThat(detail).hasStatusOk().bodyJson().extractingPath("$.phoneConfirmedAt").isNull();
		assertThat(detail).bodyJson().extractingPath("$.status").isEqualTo("SUBMITTED");
		assertThat(TestWorld.body(detail)).doesNotContain(person.phone());

		for (var staff : List.of(manager, world.chief())) {
			assertThat(staff.browser().post(review + "/approve", null)).hasStatus(HttpStatus.CONFLICT)
				.bodyJson()
				.extractingPath("$.code")
				.isEqualTo("review.phone_not_confirmed");
		}
		assertThat(person.browser().get("/api/v1/profiles/" + id)).bodyJson().extractingPath("$.status").isEqualTo("SUBMITTED");

		// Менеджер, который ведёт анкеты другого пола, номер не видит и отметить звонок не может;
		// участнику панель закрыта
		assertThat(otherManager.browser().get(review + "/phone")).hasStatus(HttpStatus.NOT_FOUND);
		assertThat(otherManager.browser().post(review + "/phone/confirm", TestWorld.called(person.phone())))
			.hasStatus(HttpStatus.NOT_FOUND);
		assertThat(person.browser().get(review + "/phone")).hasStatus(HttpStatus.FORBIDDEN);
		assertThat(phoneTrace(id)).isEmpty();

		assertThat(manager.browser().get(review + "/phone")).hasStatusOk()
			.bodyJson()
			.extractingPath("$.phone")
			.isEqualTo(person.phone());
		assertThat(phoneTrace(id)).containsExactly("phone.viewed_by_manager " + manager.userId());

		// Отметка — про номер, по которому звонили: без номера или с номером, которого у человека нет,
		// она не ставится
		assertThat(manager.browser().post(review + "/phone/confirm", null)).hasStatus(HttpStatus.BAD_REQUEST);
		assertThat(manager.browser().post(review + "/phone/confirm", "{}")).hasStatus(HttpStatus.UNPROCESSABLE_CONTENT);
		assertThat(manager.browser().post(review + "/phone/confirm", TestWorld.called("12345")))
			.hasStatus(HttpStatus.UNPROCESSABLE_CONTENT)
			.bodyJson()
			.extractingPath("$.code")
			.isEqualTo("phone.invalid");
		assertThat(manager.browser().post(review + "/phone/confirm", TestWorld.called(TestClient.newPhone())))
			.hasStatus(HttpStatus.CONFLICT)
			.bodyJson()
			.extractingPath("$.code")
			.isEqualTo("review.phone_changed");
		assertThat(manager.browser().get(review)).bodyJson().extractingPath("$.phoneConfirmedAt").isNull();

		assertThat(manager.browser().post(review + "/phone/confirm", TestWorld.called(person.phone())))
			.hasStatus(HttpStatus.NO_CONTENT);
		// Повторное нажатие ничего не меняет и в журнал второй раз не попадает
		assertThat(manager.browser().post(review + "/phone/confirm", TestWorld.called(person.phone())))
			.hasStatus(HttpStatus.NO_CONTENT);
		assertThat(phoneTrace(id)).containsExactly("phone.viewed_by_manager " + manager.userId(),
				"phone.confirmed " + manager.userId());
		assertThat(manager.browser().get(review)).bodyJson().extractingPath("$.phoneConfirmedAt").isNotNull();

		assertThat(manager.browser().post(review + "/approve", null)).hasStatus(HttpStatus.NO_CONTENT);
		assertThat(person.browser().get("/api/v1/profiles/" + id)).bodyJson().extractingPath("$.status").isEqualTo("APPROVED");
		assertThat(manager.browser().get(review)).bodyJson().extractingPath("$.status").isEqualTo("APPROVED");
		// У одобренной анкеты этим путём номер уже не открыть
		assertThat(manager.browser().get(review + "/phone")).hasStatus(HttpStatus.CONFLICT)
			.bodyJson()
			.extractingPath("$.code")
			.isEqualTo("review.not_pending");
		assertThat(phoneTrace(id)).hasSize(2);
	}

	/**
	 * Отметка о звонке остаётся у человека. Анкету вернули на доработку, он исправил её и отправил
	 * снова — звонить второй раз не нужно.
	 */
	@Test
	void confirmedPhoneSurvivesReturn() {
		var person = world.submitted(Sex.MALE, 2);
		long id = world.profileOf(person);
		var manager = world.manager(Sex.MALE);
		String review = "/api/admin/v1/reviews/" + id;
		world.confirmPhone(manager.browser(), id);
		assertThat(manager.browser().post(review + "/return", "{\"reason\":\"Фото не подходит\"}"))
			.hasStatus(HttpStatus.NO_CONTENT);
		// Пока анкета у человека, номер менеджеру не открывается
		assertThat(manager.browser().get(review + "/phone")).hasStatus(HttpStatus.CONFLICT)
			.bodyJson()
			.extractingPath("$.code")
			.isEqualTo("review.not_pending");

		assertThat(person.browser().post("/api/v1/profiles/" + id + "/submit", null)).hasStatusOk();

		assertThat(manager.browser().get(review)).bodyJson().extractingPath("$.phoneConfirmedAt").isNotNull();
		assertThat(manager.browser().post(review + "/approve", null)).hasStatus(HttpStatus.NO_CONTENT);
	}

	/**
	 * Пока номер не подтверждён, человек может исправить его в настройках — и во время самого звонка
	 * тоже. Менеджер звонил по прежнему номеру: отметка «подтверждён» на новый, непроверенный номер
	 * не ложится. Менеджер открывает номер заново и звонит по новому.
	 */
	@Test
	void numberChangedDuringTheCallIsNotConfirmed() {
		var person = world.submitted(Sex.FEMALE, 2);
		long id = world.profileOf(person);
		var manager = world.manager(Sex.FEMALE);
		String review = "/api/admin/v1/reviews/" + id;
		String fresh = TestClient.newPhone();

		// Менеджер открыл номер и звонит; человек в это время вписывает в настройках другой номер
		assertThat(manager.browser().get(review + "/phone")).bodyJson().extractingPath("$.phone").isEqualTo(person.phone());
		assertThat(person.browser().put("/api/v1/auth/phone",
				"{\"phone\":\"%s\",\"password\":\"%s\"}".formatted(fresh, TestWorld.PASSWORD)))
			.hasStatusOk();

		assertThat(manager.browser().post(review + "/phone/confirm", TestWorld.called(person.phone())))
			.hasStatus(HttpStatus.CONFLICT)
			.bodyJson()
			.extractingPath("$.code")
			.isEqualTo("review.phone_changed");
		assertThat(manager.browser().get(review)).bodyJson().extractingPath("$.phoneConfirmedAt").isNull();
		assertThat(manager.browser().post(review + "/approve", null)).hasStatus(HttpStatus.CONFLICT)
			.bodyJson()
			.extractingPath("$.code")
			.isEqualTo("review.phone_not_confirmed");
		// Номер у человека по-прежнему можно исправить: он не подтверждён
		assertThat(person.browser().get("/api/v1/auth/phone")).bodyJson().extractingPath("$.confirmed").isEqualTo(false);
		assertThat(phoneTrace(id)).containsExactly("phone.viewed_by_manager " + manager.userId());

		// Менеджер открывает номер заново — там уже новый — и звонит по нему
		assertThat(manager.browser().get(review + "/phone")).bodyJson().extractingPath("$.phone").isEqualTo(fresh);
		assertThat(manager.browser().post(review + "/phone/confirm", TestWorld.called(fresh))).hasStatus(HttpStatus.NO_CONTENT);
		assertThat(manager.browser().post(review + "/approve", null)).hasStatus(HttpStatus.NO_CONTENT);
		assertThat(phoneTrace(id)).containsExactly("phone.viewed_by_manager " + manager.userId(),
				"phone.viewed_by_manager " + manager.userId(), "phone.confirmed " + manager.userId());
	}

	/**
	 * Одобрение приходит в ту же секунду, когда человек снова отправляет возвращённую анкету
	 * (у менеджера осталась открытой старая вкладка). Номер не подтверждён — значит, анкета не должна
	 * оказаться одобренной, как бы ни легли два запроса.
	 * <p>
	 * Опасный порядок такой: одобрение прочло прежний статус («возвращена»), отправка анкеты
	 * записалась, и только потом одобрение дошло до своей записи. Если бы телефон проверялся лишь у
	 * анкеты, прочитанной как «на проверке», эта запись одобрила бы уже отправленную анкету без
	 * звонка. Тест ставит запросы именно так: пока идёт отправка, менять анкеты может только она
	 * (блокировка таблицы), а читать может любой.
	 */
	@Test
	void approvalDoesNotSlipInWhileTheProfileIsBeingSubmitted() throws Exception {
		var person = world.submitted(Sex.MALE, 2);
		long id = world.profileOf(person);
		var manager = world.manager(Sex.MALE);
		String review = "/api/admin/v1/reviews/" + id;
		assertThat(manager.browser().post(review + "/return", "{\"reason\":\"Не дозвонились\"}")).hasStatus(HttpStatus.NO_CONTENT);

		try (var worker = Executors.newSingleThreadExecutor()) {
			var approval = transactions.execute(tx -> {
				jdbc.sql("lock table profiles in share row exclusive mode").update();
				// Отправка анкеты идёт, но ещё не записана окончательно: её транзакция — эта
				assertThat(person.browser().post("/api/v1/profiles/" + id + "/submit", null)).hasStatusOk();
				var started = worker.submit(() -> manager.browser().post(review + "/approve", null));
				try {
					// Одобрение видит прежний статус и отвечает само, не дожидаясь отправки
					started.get(3, TimeUnit.SECONDS);
				}
				catch (TimeoutException e) {
					// Оно дошло до записи и ждёт отправку: чем это кончилось, видно ниже
				}
				catch (Exception e) {
					throw new IllegalStateException(e);
				}
				return started;
			});
			assertThat(approval.get(15, TimeUnit.SECONDS)).hasStatus(HttpStatus.CONFLICT)
				.bodyJson()
				.extractingPath("$.code")
				.isEqualTo("review.not_pending");
		}

		assertThat(manager.browser().get(review)).bodyJson().extractingPath("$.status").isEqualTo("SUBMITTED");
		assertThat(manager.browser().post(review + "/approve", null)).hasStatus(HttpStatus.CONFLICT)
			.bodyJson()
			.extractingPath("$.code")
			.isEqualTo("review.phone_not_confirmed");
	}

	/** Что в журнале о телефоне по этой анкете: действие и кто его сделал, по порядку. */
	private List<String> phoneTrace(long profileId) {
		return jdbc.sql("""
				select action || ' ' || actor_id from audit_log
				where subject_type = 'profile' and subject_id = :id and action like 'phone.%' order by id""")
			.param("id", profileId)
			.query(String.class)
			.list();
	}

	@Test
	void healthAnswerOpensOnlyForChiefAndLeavesTrace() {
		var person = world.withFilledProfile(Sex.MALE, 2);
		long id = world.profileOf(person);
		person.browser().put("/api/v1/consents/HEALTH", null);
		var withHealth = TestWorld.fullProfileJson(Sex.MALE).replace("\"healthNote\":null", "\"healthNote\":\"Ношу очки\"");
		assertThat(person.browser().put("/api/v1/profiles/" + id, withHealth)).hasStatusOk();
		person.browser().post("/api/v1/profiles/" + id + "/submit", null);
		var manager = world.manager(Sex.MALE);

		var detail = manager.browser().get("/api/admin/v1/reviews/" + id);
		assertThat(detail).hasStatusOk().bodyJson().extractingPath("$.hasHealthNote").isEqualTo(true);
		assertThat(TestWorld.body(detail)).doesNotContain("очки");
		assertThat(manager.browser().get("/api/admin/v1/reviews/" + id + "/health")).hasStatus(HttpStatus.FORBIDDEN);

		assertThat(world.chief().browser().get("/api/admin/v1/reviews/" + id + "/health")).hasStatusOk()
			.bodyJson()
			.extractingPath("$.healthNote")
			.isEqualTo("Ношу очки");
		assertThat(jdbc.sql("select action from audit_log where subject_type = 'profile' and subject_id = :id and action like 'profile.%viewed'")
			.param("id", id)
			.query(String.class)
			.list()).contains("profile.viewed", "profile.health_viewed");
	}

}
