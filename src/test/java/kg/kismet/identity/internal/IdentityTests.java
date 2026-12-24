package kg.kismet.identity.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

import kg.kismet.IntegrationTest;
import kg.kismet.MutableClock;
import kg.kismet.TestClient;
import kg.kismet.TestMailbox;
import kg.kismet.TestWorld;
import kg.kismet.identity.Accounts;
import kg.kismet.shared.DataProtection;
import kg.kismet.shared.EmailAddress;
import kg.kismet.shared.Role;
import kg.kismet.shared.Sex;

/** Регистрация, вход и роли — через API, с настоящей базой. Логин — почта; телефон остаётся контактом. */
@IntegrationTest
class IdentityTests {

	private static final String PASSWORD = TestWorld.PASSWORD;

	@Autowired
	MockMvcTester mvc;

	@Autowired
	TestWorld world;

	@Autowired
	TestMailbox mailbox;

	@Autowired
	StaffFixture staff;

	@Autowired
	UserRepository users;

	@Autowired
	DataProtection protection;

	@Autowired
	Accounts accounts;

	@Autowired
	MutableClock clock;

	@Autowired
	JdbcClient jdbc;

	@Test
	void registerThenLogoutThenLogin() {
		var email = TestClient.newEmail();
		var phone = TestClient.newPhone();
		var invite = world.invite();
		var browser = world.browser();

		assertThat(browser.get("/api/v1/auth/me")).hasStatusOk().bodyJson().extractingPath("$.role").isNull();
		// Шаг первый: на почту уходит письмо с кодом. Аккаунта ещё нет, человек не вошёл
		assertThat(sendCode(browser, invite, email, phone)).hasStatus(HttpStatus.NO_CONTENT);
		assertThat(user(email)).isEmpty();
		assertThat(browser.get("/api/v1/auth/me")).bodyJson().extractingPath("$.role").isNull();
		// Шаг второй: та же форма и код из письма
		assertThat(register(browser, invite, email, phone, mailbox.code(email))).hasStatus(HttpStatus.CREATED);
		assertThat(browser.get("/api/v1/auth/me")).bodyJson().extractingPath("$.role").isEqualTo("PARTICIPANT");
		// Согласие, отмеченное при регистрации, записано
		assertThat(browser.get("/api/v1/consents")).bodyJson().extractingPath("$[0].purpose").isEqualTo("PROFILE");

		assertThat(browser.post("/api/v1/auth/logout", null)).hasStatus(HttpStatus.NO_CONTENT);
		assertThat(browser.get("/api/v1/consents")).hasStatus(HttpStatus.UNAUTHORIZED);

		// Почту можно набрать заглавными буквами и с пробелом на конце
		assertThat(browser.post("/api/v1/auth/login", TestWorld.loginJson(email.toUpperCase() + " ", PASSWORD))).hasStatusOk();
		assertThat(browser.get("/api/v1/auth/me")).bodyJson().extractingPath("$.role").isEqualTo("PARTICIPANT");
	}

	@Test
	void relativeRegistersAsRepresentative() {
		var representative = world.representative();

		assertThat(representative.browser().get("/api/v1/auth/me")).bodyJson()
			.extractingPath("$.role")
			.isEqualTo("REPRESENTATIVE");
	}

	@Test
	void inviteWorksOnceAndSurvivesFailedRegistration() {
		var invite = world.invite();
		var existing = world.participant();

		// Номер или почта заняты: письмо не уходит, приглашение не сгорает
		var unlucky = TestClient.newEmail();
		refused(sendCode(world.browser(), invite, unlucky, existing.phone()), HttpStatus.CONFLICT, "phone.taken");
		refused(sendCode(world.browser(), invite, existing.email(), TestClient.newPhone()), HttpStatus.CONFLICT, "email.taken");
		assertThat(mailbox.count(unlucky)).isZero();

		var email = TestClient.newEmail();
		var phone = TestClient.newPhone();
		var browser = world.browser();
		assertThat(sendCode(browser, invite, email, phone)).hasStatus(HttpStatus.NO_CONTENT);
		assertThat(register(browser, invite, email, phone, mailbox.code(email))).hasStatus(HttpStatus.CREATED);

		// Второй раз то же приглашение не работает; несуществующее и просроченное — тоже. Письмо не уходит
		long manager = staff.create(Role.MANAGER, Sex.MALE, TestClient.newEmail(), PASSWORD).id();
		for (var code : new String[] { invite, "NOSUCHCD", staff.expiredInvite(manager) }) {
			var fresh = TestClient.newEmail();
			refused(sendCode(world.browser(), code, fresh, TestClient.newPhone()), HttpStatus.CONFLICT, "invite.invalid");
			assertThat(mailbox.count(fresh)).isZero();
			assertThat(user(fresh)).isEmpty();
		}
	}

	/**
	 * Пока человек ждал письмо, его номер занял другой. Отказ не тратит ни приглашение, ни код из
	 * письма: исправив номер, человек заканчивает регистрацию с тем же кодом.
	 */
	@Test
	void phoneTakenBetweenStepsBurnsNeitherInviteNorCode() {
		var invite = world.invite();
		var email = TestClient.newEmail();
		var phone = TestClient.newPhone();
		var browser = world.browser();
		assertThat(sendCode(browser, invite, email, phone)).hasStatus(HttpStatus.NO_CONTENT);
		var code = mailbox.code(email);
		world.participant(phone, TestClient.newEmail());

		refused(register(browser, invite, email, phone, code), HttpStatus.CONFLICT, "phone.taken");
		assertThat(user(email)).isEmpty();

		assertThat(register(browser, invite, email, TestClient.newPhone(), code)).hasStatus(HttpStatus.CREATED);
	}

	@Test
	void formIsCheckedBeforeAnyLetterIsSent() {
		var email = TestClient.newEmail();
		var phone = TestClient.newPhone();
		var json = TestWorld.registerJson(world.invite(), email, phone, PASSWORD, false, null);

		for (var bad : List.of(json.replace("\"adult\":true", "\"adult\":false"),
				json.replace("\"notMarried\":true", "\"notMarried\":false"), json.replace(PASSWORD, "short"))) {
			refused(world.browser().post("/api/v1/auth/register/code", bad), HttpStatus.UNPROCESSABLE_CONTENT, "validation.failed");
		}
		refused(world.browser().post("/api/v1/auth/register/code", json.replace("[\"PROFILE\"]", "[]")),
				HttpStatus.UNPROCESSABLE_CONTENT, "consent.required");
		refused(world.browser().post("/api/v1/auth/register/code", json.replace(phone, "12345")),
				HttpStatus.UNPROCESSABLE_CONTENT, "phone.invalid");
		for (var notEmail : List.of("not-an-email", "name@", "@mail.kg", "имя@почта.кг", "a b@mail.kg")) {
			refused(world.browser().post("/api/v1/auth/register/code", json.replace(email, notEmail)),
					HttpStatus.UNPROCESSABLE_CONTENT, "email.invalid");
		}
		assertThat(mailbox.count(email)).isZero();
	}

	/** В базе нет ни почты, ни телефона, ни пароля открытым текстом. */
	@Test
	void emailPhoneAndPasswordAreNotStoredInClear() {
		var person = world.participant();

		var row = jdbc.sql("""
				select email_sealed || phone_sealed || password_hash || encode(email_index, 'escape') || encode(phone_index, 'escape')
				from users where id = :id""").param("id", person.userId()).query(String.class).single();
		assertThat(row).doesNotContain(person.email())
			.doesNotContain(person.email().substring(0, person.email().indexOf('@')))
			.doesNotContain(person.phone().substring(1))
			.doesNotContain(PASSWORD);
		assertThat(accounts.phoneOf(person.userId()).orElseThrow().value()).isEqualTo(person.phone());
		assertThat(user(person.email()).orElseThrow().id()).isEqualTo(person.userId());
	}

	/** Перебор пароля: после пяти ошибок — задержка, которая проходит сама. Аккаунт не блокируется навсегда. */
	@Test
	void wrongPasswordsCauseGrowingDelay() {
		var person = world.participant();
		var attacker = world.browser();

		for (int i = 0; i < 5; i++) {
			refused(attacker.post("/api/v1/auth/login", TestWorld.loginJson(person.email(), "wrong-password")),
					HttpStatus.UNAUTHORIZED, "auth.invalid");
		}
		// Теперь не пускает даже верный пароль
		assertThat(attacker.post("/api/v1/auth/login", TestWorld.loginJson(person.email(), PASSWORD)))
			.hasStatus(HttpStatus.TOO_MANY_REQUESTS)
			.bodyJson()
			.extractingPath("$.retryAfterSeconds")
			.isEqualTo(31);

		clock.advance(Duration.ofSeconds(31));
		assertThat(attacker.post("/api/v1/auth/login", TestWorld.loginJson(person.email(), PASSWORD))).hasStatusOk();
	}

	@Test
	void unknownEmailLooksLikeWrongPassword() {
		var person = world.participant();

		refused(world.browser().post("/api/v1/auth/login", TestWorld.loginJson(TestClient.newEmail(), PASSWORD)),
				HttpStatus.UNAUTHORIZED, "auth.invalid");
		// То, что почтой не является, — тот же ответ: по нему не понять, что именно не так.
		// Телефон больше не логин: войти по нему нельзя, даже зная пароль
		for (var notEmail : List.of("not-an-email", "name@", person.phone())) {
			refused(world.browser().post("/api/v1/auth/login", TestWorld.loginJson(notEmail, PASSWORD)),
					HttpStatus.UNAUTHORIZED, "auth.invalid");
		}
	}

	/** «Кто я» в панели: сотрудник видит себя; участник и гость для панели — никто. */
	@Test
	void adminMeAnswersOnlyToStaff() {
		var manager = world.manager(Sex.FEMALE);

		assertThat(TestWorld.body(manager.browser().get("/api/admin/v1/auth/me")))
			.isEqualTo("{\"id\":" + manager.userId() + ",\"role\":\"MANAGER\",\"managesSex\":\"FEMALE\"}");

		var nobody = "{\"id\":null,\"role\":null,\"managesSex\":null}";
		assertThat(TestWorld.body(world.participant().browser().get("/api/admin/v1/auth/me"))).isEqualTo(nobody);
		assertThat(TestWorld.body(world.browser().get("/api/admin/v1/auth/me"))).isEqualTo(nobody);
	}

	@Test
	void blockedUserLosesSessionAndCannotLogin() {
		var person = world.participant();

		accounts.block(person.userId(), person.userId());

		assertThat(person.browser().get("/api/v1/consents")).hasStatus(HttpStatus.UNAUTHORIZED);
		assertThat(person.browser().post("/api/v1/auth/login", TestWorld.loginJson(person.email(), PASSWORD)))
			.hasStatus(HttpStatus.UNAUTHORIZED);
	}

	@Test
	void changingPasswordKeepsThisSessionAndClosesOthers() {
		var person = world.participant();
		var phoneBrowser = person.browser();
		var laptop = world.browser();
		assertThat(laptop.post("/api/v1/auth/login", TestWorld.loginJson(person.email(), PASSWORD))).hasStatusOk();

		assertThat(laptop.post("/api/v1/auth/password",
				"{\"currentPassword\":\"nope-nope-1\",\"newPassword\":\"brand-new-pass-2\"}"))
			.hasStatus(HttpStatus.UNPROCESSABLE_CONTENT);
		assertThat(laptop.post("/api/v1/auth/password",
				"{\"currentPassword\":\"" + PASSWORD + "\",\"newPassword\":\"brand-new-pass-2\"}"))
			.hasStatus(HttpStatus.NO_CONTENT);

		assertThat(laptop.get("/api/v1/consents")).hasStatusOk();
		assertThat(phoneBrowser.get("/api/v1/consents")).hasStatus(HttpStatus.UNAUTHORIZED);
		assertThat(phoneBrowser.post("/api/v1/auth/login", TestWorld.loginJson(person.email(), "brand-new-pass-2")))
			.hasStatusOk();
		// Смена пароля участника записана в журнал один раз: неудачная попытка следа не оставляет
		assertThat(audited(person.userId(), "user.password_changed")).isEqualTo(1);
	}

	@Test
	void participantCannotUseManagerPanelAndViceVersa() {
		var participant = world.participant();

		assertThat(participant.browser().get("/api/admin/v1/invites")).hasStatus(HttpStatus.FORBIDDEN);
		// Аккаунт участника в панели менеджера «не существует»
		assertThat(world.browser().post("/api/admin/v1/auth/login", TestWorld.loginJson(participant.email(), PASSWORD)))
			.hasStatus(HttpStatus.UNAUTHORIZED);

		var managerEmail = TestClient.newEmail();
		staff.create(Role.MANAGER, Sex.FEMALE, managerEmail, PASSWORD);
		assertThat(world.browser().post("/api/v1/auth/login", TestWorld.loginJson(managerEmail, PASSWORD)))
			.hasStatus(HttpStatus.UNAUTHORIZED);
	}

	/** Вход в панель — почта и пароль, одним шагом. Главный менеджер создаёт код приглашения и менеджера. */
	@Test
	void chiefSignsInWithEmailAndCreatesManager() {
		var chiefEmail = TestClient.newEmail();
		long chiefId = staff.create(Role.CHIEF_MANAGER, null, chiefEmail, PASSWORD).id();
		var browser = world.browser();

		assertThat(browser.post("/api/admin/v1/invites", null)).hasStatus(HttpStatus.UNAUTHORIZED);
		refused(browser.post("/api/admin/v1/auth/login", TestWorld.loginJson(chiefEmail, "not-his-password")),
				HttpStatus.UNAUTHORIZED, "auth.invalid");
		assertThat(browser.post("/api/admin/v1/auth/login", TestWorld.loginJson(chiefEmail, PASSWORD))).hasStatusOk()
			.bodyJson()
			.extractingPath("$.role")
			.isEqualTo("CHIEF_MANAGER");

		// Панель открыта сразу после пароля
		var invite = browser.post("/api/admin/v1/invites", null);
		assertThat(invite).hasStatus(HttpStatus.CREATED);
		assertThat(TestWorld.text(invite, "code")).matches("[A-Z2-9]{8}");

		var managerEmail = TestClient.newEmail();
		var create = "{\"email\":\"%s\",\"password\":\"%s\",\"managesSex\":\"FEMALE\"}";
		assertThat(browser.post("/api/admin/v1/managers", create.formatted(managerEmail, PASSWORD)))
			.hasStatus(HttpStatus.CREATED);
		// Главный видит в списке почту менеджера: по ней менеджер входит. Телефона у менеджера нет
		assertThat(TestWorld.body(browser.get("/api/admin/v1/managers"))).contains("\"email\":\"" + managerEmail + "\"");
		assertThat(accounts.phoneOf(user(managerEmail).orElseThrow().id())).isEmpty();
		refused(browser.post("/api/admin/v1/managers", create.formatted(managerEmail, PASSWORD)), HttpStatus.CONFLICT,
				"email.taken");
		refused(browser.post("/api/admin/v1/managers", create.formatted("not-an-email", PASSWORD)),
				HttpStatus.UNPROCESSABLE_CONTENT, "email.invalid");
		assertThat(audited(chiefId, "staff.created")).isEqualTo(1);

		assertThat(world.browser().post("/api/admin/v1/auth/login", TestWorld.loginJson(managerEmail, PASSWORD)))
			.hasStatusOk()
			.bodyJson()
			.extractingPath("$.managesSex")
			.isEqualTo("FEMALE");
	}

	/** Первый пароль менеджеру задаёт главный. Менеджер заменяет его своим — и главный его больше не знает. */
	@Test
	void managerChangesOwnPassword() {
		var manager = world.manager(Sex.FEMALE);
		var office = manager.browser();
		var home = world.browser();
		assertThat(home.post("/api/admin/v1/auth/login", TestWorld.loginJson(manager.email(), PASSWORD))).hasStatusOk();

		refused(office.post("/api/admin/v1/auth/password",
				"{\"currentPassword\":\"nope-nope-nope-1\",\"newPassword\":\"my-own-password-2\"}"),
				HttpStatus.UNPROCESSABLE_CONTENT, "password.wrong");
		// Для менеджера пароль длиннее, чем для участника: не короче 10 знаков
		refused(office.post("/api/admin/v1/auth/password",
				"{\"currentPassword\":\"" + PASSWORD + "\",\"newPassword\":\"short-1\"}"), HttpStatus.UNPROCESSABLE_CONTENT,
				"validation.failed");
		assertThat(office.post("/api/admin/v1/auth/password",
				"{\"currentPassword\":\"" + PASSWORD + "\",\"newPassword\":\"my-own-password-2\"}"))
			.hasStatus(HttpStatus.NO_CONTENT);

		// Вход, с которого меняли, остаётся; остальные закрыты
		assertThat(office.get("/api/admin/v1/invites")).hasStatusOk();
		assertThat(home.get("/api/admin/v1/invites")).hasStatus(HttpStatus.UNAUTHORIZED);
		assertThat(home.post("/api/admin/v1/auth/login", TestWorld.loginJson(manager.email(), PASSWORD)))
			.hasStatus(HttpStatus.UNAUTHORIZED);
		assertThat(home.post("/api/admin/v1/auth/login", TestWorld.loginJson(manager.email(), "my-own-password-2")))
			.hasStatusOk();
		assertThat(audited(manager.userId(), "staff.password_changed")).isEqualTo(1);
	}

	/** Пароль менеджера меняет только вошедший менеджер: гостю и участнику этот адрес закрыт. */
	@Test
	void staffPasswordChangeNeedsStaffLogin() {
		var change = "{\"currentPassword\":\"" + PASSWORD + "\",\"newPassword\":\"my-own-password-2\"}";

		assertThat(world.browser().post("/api/admin/v1/auth/password", change)).hasStatus(HttpStatus.UNAUTHORIZED);
		assertThat(world.participant().browser().post("/api/admin/v1/auth/password", change)).hasStatus(HttpStatus.FORBIDDEN);
	}

	@Test
	void ordinaryManagerCannotCreateManagers() {
		var browser = world.manager(Sex.MALE).browser();

		assertThat(browser.post("/api/admin/v1/invites", null)).hasStatus(HttpStatus.CREATED);
		assertThat(browser.get("/api/admin/v1/managers")).hasStatus(HttpStatus.FORBIDDEN);
		assertThat(browser.post("/api/admin/v1/managers",
				"{\"email\":\"" + TestClient.newEmail() + "\",\"password\":\"" + PASSWORD + "\",\"managesSex\":\"MALE\"}"))
			.hasStatus(HttpStatus.FORBIDDEN);
	}

	@Test
	void writeWithoutCsrfTokenIsRejected() {
		assertThat(mvc.post()
			.uri("/api/v1/auth/login")
			.contentType("application/json")
			.content(TestWorld.loginJson("someone@mail.kg", "x"))).hasStatus(HttpStatus.FORBIDDEN);
	}

	private static MvcTestResult sendCode(TestClient browser, String invite, String email, String phone) {
		return browser.post("/api/v1/auth/register/code", TestWorld.registerJson(invite, email, phone, PASSWORD, false, null));
	}

	private static MvcTestResult register(TestClient browser, String invite, String email, String phone, String emailCode) {
		return browser.post("/api/v1/auth/register", TestWorld.registerJson(invite, email, phone, PASSWORD, false, emailCode));
	}

	private static void refused(MvcTestResult result, HttpStatus status, String code) {
		assertThat(result).hasStatus(status).bodyJson().extractingPath("$.code").isEqualTo(code);
	}

	private Optional<UserRepository.UserRow> user(String email) {
		return users.findByEmailIndex(Emails.index(protection, EmailAddress.parse(email).orElseThrow()));
	}

	private long audited(long actorId, String action) {
		return jdbc.sql("select count(*) from audit_log where actor_id = :id and action = :action")
			.param("id", actorId)
			.param("action", action)
			.query(Long.class)
			.single();
	}

}
