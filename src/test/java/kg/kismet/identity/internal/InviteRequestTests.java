package kg.kismet.identity.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

import kg.kismet.IntegrationTest;
import kg.kismet.MutableClock;
import kg.kismet.TestClient;
import kg.kismet.TestMailbox;
import kg.kismet.TestWorld;
import kg.kismet.shared.Sex;

/**
 * Заявка на приглашение: человек без кода оставляет имя и телефон, менеджер того же пола
 * перезванивает и выдаёт код. Форма открыта всем — поэтому проверяем и то, чего она не даёт сделать.
 */
@IntegrationTest
class InviteRequestTests {

	private static final String QUEUE = "/api/admin/v1/invite-requests";

	@Autowired
	TestWorld world;

	@Autowired
	TestMailbox mailbox;

	@Autowired
	MutableClock clock;

	@Autowired
	JdbcClient jdbc;

	@Autowired
	InviteRequestService service;

	@Test
	void personLeavesRequestManagerOfSameSexIssuesCodeAndRegistrationErasesRequest() {
		var phone = TestClient.newPhone();
		assertThat(submit("Айгерим", phone, Sex.FEMALE)).hasStatus(HttpStatus.NO_CONTENT);

		// Заявку девушки видит женщина-менеджер и главный менеджер; мужчина-менеджер — нет
		var woman = world.manager(Sex.FEMALE);
		var man = world.manager(Sex.MALE);
		long id = idOf(woman, phone);
		assertThat(woman.browser().get(QUEUE)).bodyJson()
			.extractingPath("$[?(@.id == " + id + ")]")
			.asArray()
			.singleElement()
			.asString()
			.contains("name=Айгерим", "phone=" + phone, "sex=FEMALE", "invited=false", "registered=false");
		assertThat(found(man, phone)).isFalse();
		assertThat(found(world.chief(), phone)).isTrue();

		// Чужую заявку мужчина-менеджер и обработать не может
		refused(man.browser().post(QUEUE + "/" + id + "/invite", null), HttpStatus.CONFLICT, "invite_request.gone");
		refused(man.browser().post(QUEUE + "/" + id + "/decline", null), HttpStatus.CONFLICT, "invite_request.gone");

		var issued = woman.browser().post(QUEUE + "/" + id + "/invite", null);
		assertThat(issued).hasStatus(HttpStatus.CREATED);
		var code = TestWorld.text(issued, "code");
		// Код остаётся в заявке — номер и код нужны менеджеру, чтобы отправить код человеку
		assertThat(woman.browser().get(QUEUE)).bodyJson()
			.extractingPath("$[?(@.id == " + id + ")]")
			.asArray()
			.singleElement()
			.asString()
			.contains("invited=true", "code=" + code, "phone=" + phone);

		// Человек регистрируется по этому коду — заявка удаляется целиком
		var email = TestClient.newEmail();
		var browser = world.browser();
		assertThat(browser.post("/api/v1/auth/register/code", TestWorld.registerJson(code, email, phone, TestWorld.PASSWORD, false, null)))
			.hasStatus(HttpStatus.NO_CONTENT);
		assertThat(browser.post("/api/v1/auth/register",
				TestWorld.registerJson(code, email, phone, TestWorld.PASSWORD, false, mailbox.code(email))))
			.hasStatus(HttpStatus.CREATED);
		assertThat(jdbc.sql("select count(*) from invite_requests where id = :id").param("id", id).query(Integer.class).single())
			.isZero();
	}

	@Test
	void nameAndPhoneAreStoredSealed() {
		// Номер, у которого уже есть аккаунт: так видно, что отпечатки в двух таблицах разные
		var person = world.participant();
		var phone = person.phone();
		assertThat(submit("Бакыт уулу Нурлан", phone, Sex.MALE)).hasStatus(HttpStatus.NO_CONTENT);

		var stored = jdbc.sql("""
				select name_sealed || '|' || phone_sealed || '|' || encode(phone_index, 'escape')
				from invite_requests order by id desc limit 1""").query(String.class).single();
		assertThat(stored).doesNotContain("Нурлан", "Бакыт", phone, phone.substring(1), phone.substring(4));
		// По отпечаткам нельзя сопоставить, кто из подавших заявку уже зарегистрирован
		assertThat(jdbc.sql("""
				select count(*) from invite_requests r
				where r.phone_index = (select phone_index from users where id = :id)""")
			.param("id", person.userId())
			.query(Integer.class)
			.single()).isZero();
	}

	@Test
	void secondRequestFromSamePhoneAnswersTheSameAndAddsNothing() {
		var phone = TestClient.newPhone();
		assertThat(submit("Алия", phone, Sex.FEMALE)).hasStatus(HttpStatus.NO_CONTENT);
		// Тот же номер, записанный по-другому, и другое имя — человек уже в очереди
		assertThat(submit("Алия Садыкова", "0" + phone.substring(4, 7) + " " + phone.substring(7), Sex.FEMALE))
			.hasStatus(HttpStatus.NO_CONTENT);

		var woman = world.manager(Sex.FEMALE);
		assertThat(woman.browser().get(QUEUE)).bodyJson()
			.extractingPath("$[?(@.phone == '" + phone + "')].name")
			.asArray()
			.containsExactly("Алия");
	}

	@Test
	void formIsCheckedAndJunkIsNotStored() {
		int before = total();
		var phone = TestClient.newPhone();
		for (var name : new String[] { "А", "Иван2", "http://spam.example", "Купи слона дёшево прямо сейчас и навсегда!!!", "  " }) {
			assertThat(submit(name, phone, Sex.MALE)).as(name).hasStatus(HttpStatus.UNPROCESSABLE_CONTENT);
		}
		refused(submit("Иван2", phone, Sex.MALE), HttpStatus.UNPROCESSABLE_CONTENT, "name.invalid");
		refused(submit("Эрлан", "12345", Sex.MALE), HttpStatus.UNPROCESSABLE_CONTENT, "phone.invalid");
		refused(world.browser().post("/api/v1/invite-requests", json("Эрлан", phone, "MALE", false, null)),
				HttpStatus.UNPROCESSABLE_CONTENT, "consent.required");
		assertThat(world.browser().post("/api/v1/invite-requests", json("Эрлан", phone, "OTHER", true, null)))
			.hasStatus(HttpStatus.BAD_REQUEST);

		// Поле-ловушку заполняют только программы: им отвечаем «принято» и ничего не сохраняем
		assertThat(world.browser().post("/api/v1/invite-requests", json("Эрлан", phone, "MALE", true, "http://spam.example")))
			.hasStatus(HttpStatus.NO_CONTENT);
		assertThat(total()).isEqualTo(before);

		// Имена с дефисом, апострофом и из двух-трёх слов — настоящие
		for (var name : new String[] { "Анна-Мария", "Айша кызы Жылдыз", "D'Arcy", "  Эрлан  " }) {
			assertThat(submit(name, TestClient.newPhone(), Sex.MALE)).as(name).hasStatus(HttpStatus.NO_CONTENT);
		}
		assertThat(total()).isEqualTo(before + 4);
	}

	@Test
	void declinedRequestLosesNameAndPhoneAtOnceAndPersonMayApplyAgain() {
		var phone = TestClient.newPhone();
		assertThat(submit("Тимур", phone, Sex.MALE)).hasStatus(HttpStatus.NO_CONTENT);
		var man = world.manager(Sex.MALE);
		long id = idOf(man, phone);

		assertThat(man.browser().post(QUEUE + "/" + id + "/decline", null)).hasStatus(HttpStatus.NO_CONTENT);

		assertThat(jdbc.sql("""
				select status || '|' || coalesce(name_sealed, '') || '|' || coalesce(phone_sealed, '') || '|'
				    || coalesce(encode(phone_index, 'hex'), '')
				from invite_requests where id = :id""").param("id", id).query(String.class).single()).isEqualTo("DECLINED|||");
		assertThat(found(man, phone)).isFalse();
		assertThat(journal("invite_request.declined", id)).isEqualTo(1);
		// Обработанную заявку второй раз не обработать
		refused(man.browser().post(QUEUE + "/" + id + "/invite", null), HttpStatus.CONFLICT, "invite_request.gone");
		refused(man.browser().post(QUEUE + "/" + id + "/decline", null), HttpStatus.CONFLICT, "invite_request.gone");

		assertThat(submit("Тимур", phone, Sex.MALE)).hasStatus(HttpStatus.NO_CONTENT);
		assertThat(found(man, phone)).isTrue();
	}

	@Test
	void requestGetsOneCodeEvenIfTwoManagersPressAtOnce() throws Exception {
		var phone = TestClient.newPhone();
		assertThat(submit("Мээрим", phone, Sex.FEMALE)).hasStatus(HttpStatus.NO_CONTENT);
		var first = world.manager(Sex.FEMALE);
		var second = world.chief();
		long id = idOf(first, phone);
		int invites = jdbc.sql("select count(*) from invites").query(Integer.class).single();

		var statuses = new java.util.concurrent.CopyOnWriteArrayList<Integer>();
		var start = new java.util.concurrent.CountDownLatch(1);
		var threads = java.util.stream.Stream.of(first, second).map(manager -> new Thread(() -> {
			try {
				start.await();
				statuses.add(manager.browser().post(QUEUE + "/" + id + "/invite", null).getResponse().getStatus());
			}
			catch (InterruptedException e) {
				Thread.currentThread().interrupt();
			}
		})).toList();
		threads.forEach(Thread::start);
		start.countDown();
		for (var thread : threads) {
			thread.join(20_000);
		}

		assertThat(statuses).containsExactlyInAnyOrder(HttpStatus.CREATED.value(), HttpStatus.CONFLICT.value());
		// Проигравший не оставил ни кода, ни записи в журнале
		assertThat(jdbc.sql("select count(*) from invites").query(Integer.class).single()).isEqualTo(invites + 1);
		assertThat(journal("invite_request.invited", id)).isEqualTo(1);
	}

	@Test
	void queueIsNotEndless() {
		var man = world.manager(Sex.MALE);
		int open = jdbc.sql("select count(*) from invite_requests where status = 'NEW'").query(Integer.class).single();
		// Добиваем очередь до предела чужими «заявками» прямо в базе
		jdbc.sql("""
				insert into invite_requests (sex, name_sealed, phone_sealed, phone_index, created_at)
				select 'MALE', 'x', 'x', decode(md5('queue-test' || n), 'hex'), now() from generate_series(1, :n) n""")
			.param("n", 500 - open)
			.update();
		try {
			refused(submit("Азамат", TestClient.newPhone(), Sex.MALE), HttpStatus.SERVICE_UNAVAILABLE, "invite_request.later");
		}
		finally {
			jdbc.sql("delete from invite_requests where name_sealed = 'x'").update();
		}
		assertThat(submit("Азамат", TestClient.newPhone(), Sex.MALE)).hasStatus(HttpStatus.NO_CONTENT);
		assertThat(man.browser().get(QUEUE)).hasStatusOk();
	}

	@Test
	void requestIsErasedThirtyDaysAfterItWasLeftWhateverHappenedToIt() {
		var waiting = TestClient.newPhone();
		var invited = TestClient.newPhone();
		assertThat(submit("Салтанат", waiting, Sex.FEMALE)).hasStatus(HttpStatus.NO_CONTENT);
		assertThat(submit("Назира", invited, Sex.FEMALE)).hasStatus(HttpStatus.NO_CONTENT);
		var woman = world.manager(Sex.FEMALE);
		long waitingId = idOf(woman, waiting);
		long invitedId = idOf(woman, invited);
		assertThat(woman.browser().post(QUEUE + "/" + invitedId + "/invite", null)).hasStatus(HttpStatus.CREATED);

		clock.advance(Duration.ofDays(30).minusMinutes(1));
		service.forget();
		assertThat(left(waitingId, invitedId)).isEqualTo(2);

		clock.advance(Duration.ofMinutes(2));
		service.forget();
		assertThat(left(waitingId, invitedId)).isZero();
		// Выданный код при этом остался действующим кодом приглашения
		assertThat(found(woman, waiting)).isFalse();
	}

	@Test
	void managerSeesThatNumberAlreadyHasAccount() {
		var person = world.participant();
		assertThat(submit("Канат", person.phone(), Sex.MALE)).hasStatus(HttpStatus.NO_CONTENT);

		var man = world.manager(Sex.MALE);
		assertThat(man.browser().get(QUEUE)).bodyJson()
			.extractingPath("$[?(@.phone == '" + person.phone() + "')].registered")
			.asArray()
			.containsExactly(true);
	}

	@Test
	void queueIsForStaffOnly() {
		assertThat(world.browser().get(QUEUE)).hasStatus(HttpStatus.UNAUTHORIZED);
		assertThat(world.participant().browser().get(QUEUE)).hasStatus(HttpStatus.FORBIDDEN);
		assertThat(world.participant().browser().post(QUEUE + "/1/invite", null)).hasStatus(HttpStatus.FORBIDDEN);
		// Подать заявку можно и не выходя из своего аккаунта: адрес открыт всем
		assertThat(world.browser().post("/api/v1/invite-requests", json("Гульнара", TestClient.newPhone(), "FEMALE", true, null)))
			.hasStatus(HttpStatus.NO_CONTENT);
	}

	private MvcTestResult submit(String name, String phone, Sex sex) {
		return world.browser().post("/api/v1/invite-requests", json(name, phone, sex.name(), true, null));
	}

	private static String json(String name, String phone, String sex, boolean consent, String website) {
		return "{\"name\":\"%s\",\"phone\":\"%s\",\"sex\":\"%s\",\"consent\":%s%s}".formatted(name, phone, sex, consent,
				website == null ? "" : ",\"website\":\"" + website + "\"");
	}

	private boolean found(TestWorld.Person manager, String phone) {
		return TestWorld.body(manager.browser().get(QUEUE)).contains(phone);
	}

	private long idOf(TestWorld.Person manager, String phone) {
		var result = manager.browser().get(QUEUE);
		assertThat(result).hasStatusOk();
		var ids = com.jayway.jsonpath.JsonPath.<java.util.List<Number>>read(TestWorld.body(result),
				"$[?(@.phone == '" + phone + "')].id");
		assertThat(ids).hasSize(1);
		return ids.getFirst().longValue();
	}

	private int total() {
		return jdbc.sql("select count(*) from invite_requests").query(Integer.class).single();
	}

	private int left(long... ids) {
		return jdbc.sql("select count(*) from invite_requests where id in (:ids)")
			.param("ids", java.util.Arrays.stream(ids).boxed().toList())
			.query(Integer.class)
			.single();
	}

	private int journal(String action, long id) {
		return jdbc.sql("select count(*) from audit_log where action = :action and subject_type = 'invite_request' and subject_id = :id")
			.param("action", action)
			.param("id", id)
			.query(Integer.class)
			.single();
	}

	private static void refused(MvcTestResult result, HttpStatus status, String code) {
		assertThat(result).hasStatus(status);
		assertThat(result).bodyJson().extractingPath("$.code").isEqualTo(code);
	}

}
