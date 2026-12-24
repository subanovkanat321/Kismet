package kg.kismet.identity.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

import kg.kismet.MutableClock;
import kg.kismet.TestClient;
import kg.kismet.TestWorld;
import kg.kismet.TestcontainersConfiguration;
import kg.kismet.identity.Accounts;
import kg.kismet.shared.DataProtection;
import kg.kismet.shared.Role;
import kg.kismet.shared.Sex;

/** Регистрация, вход, роли и второй шаг входа менеджера — через API, с настоящей базой. */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@AutoConfigureMockMvc
class IdentityTests {

	private static final String PASSWORD = "correct-horse-1";

	@Autowired
	MockMvcTester mvc;

	@Autowired
	RegistrationService registration;

	@Autowired
	InviteRepository invites;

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
		var phone = TestClient.newPhone();
		var browser = new TestClient(mvc);

		assertThat(browser.get("/api/v1/auth/me")).hasStatusOk().bodyJson().extractingPath("$.role").isNull();
		assertThat(browser.post("/api/v1/auth/register", registerJson(newInvite(), phone, false)))
			.hasStatus(HttpStatus.CREATED);
		assertThat(browser.get("/api/v1/auth/me")).bodyJson().extractingPath("$.role").isEqualTo("PARTICIPANT");
		// Согласие, отмеченное при регистрации, записано
		assertThat(browser.get("/api/v1/consents")).bodyJson().extractingPath("$[0].purpose").isEqualTo("PROFILE");

		assertThat(browser.post("/api/v1/auth/logout", null)).hasStatus(HttpStatus.NO_CONTENT);
		assertThat(browser.get("/api/v1/consents")).hasStatus(HttpStatus.UNAUTHORIZED);

		// Номер можно набрать по-местному
		var local = "0" + phone.substring(4);
		assertThat(browser.post("/api/v1/auth/login", loginJson(local, PASSWORD))).hasStatusOk();
		assertThat(browser.get("/api/v1/auth/me")).bodyJson().extractingPath("$.role").isEqualTo("PARTICIPANT");
	}

	@Test
	void relativeRegistersAsRepresentative() {
		var browser = new TestClient(mvc);

		assertThat(browser.post("/api/v1/auth/register", registerJson(newInvite(), TestClient.newPhone(), true)))
			.hasStatus(HttpStatus.CREATED)
			.bodyJson()
			.extractingPath("$.role")
			.isEqualTo("REPRESENTATIVE");
	}

	@Test
	void inviteWorksOnceAndSurvivesFailedRegistration() {
		var invite = newInvite();
		var takenPhone = TestClient.newPhone();
		assertThat(new TestClient(mvc).post("/api/v1/auth/register", registerJson(newInvite(), takenPhone, false)))
			.hasStatus(HttpStatus.CREATED);

		// Номер занят: регистрация откатилась целиком, код не сгорел
		assertThat(new TestClient(mvc).post("/api/v1/auth/register", registerJson(invite, takenPhone, false)))
			.hasStatus(HttpStatus.CONFLICT)
			.bodyJson()
			.extractingPath("$.code")
			.isEqualTo("phone.taken");
		assertThat(new TestClient(mvc).post("/api/v1/auth/register", registerJson(invite, TestClient.newPhone(), false)))
			.hasStatus(HttpStatus.CREATED);
		// Второй раз тот же код не работает; несуществующий и просроченный — тоже
		for (var code : new String[] { invite, "NOSUCHCD", expiredInvite() }) {
			var phone = TestClient.newPhone();
			assertThat(new TestClient(mvc).post("/api/v1/auth/register", registerJson(code, phone, false)))
				.hasStatus(HttpStatus.CONFLICT)
				.bodyJson()
				.extractingPath("$.code")
				.isEqualTo("invite.invalid");
			assertThat(users.findByPhoneIndex(protection.index(phone))).isEmpty();
		}
	}

	@Test
	void registrationRequiresAdultUnmarriedAndConsent() {
		var json = registerJson(newInvite(), TestClient.newPhone(), false);

		assertThat(new TestClient(mvc).post("/api/v1/auth/register", json.replace("\"adult\":true", "\"adult\":false")))
			.hasStatus(HttpStatus.UNPROCESSABLE_CONTENT);
		assertThat(new TestClient(mvc).post("/api/v1/auth/register", json.replace("[\"PROFILE\"]", "[]")))
			.hasStatus(HttpStatus.UNPROCESSABLE_CONTENT)
			.bodyJson()
			.extractingPath("$.code")
			.isEqualTo("consent.required");
		assertThat(new TestClient(mvc).post("/api/v1/auth/register", json.replace(PASSWORD, "short")))
			.hasStatus(HttpStatus.UNPROCESSABLE_CONTENT);
	}

	/** В базе нет ни телефона, ни пароля открытым текстом. */
	@Test
	void phoneAndPasswordAreNotStoredInClear() {
		var phone = TestClient.newPhone();
		new TestClient(mvc).post("/api/v1/auth/register", registerJson(newInvite(), phone, false));

		var user = users.findByPhoneIndex(protection.index(phone)).orElseThrow();
		var row = jdbc.sql("select phone_sealed || password_hash || encode(phone_index, 'escape') from users where id = :id")
			.param("id", user.id())
			.query(String.class)
			.single();
		assertThat(row).doesNotContain(phone.substring(1)).doesNotContain(PASSWORD);
		assertThat(accounts.phoneOf(user.id()).orElseThrow().value()).isEqualTo(phone);
	}

	/** Перебор пароля: после пяти ошибок — задержка, которая проходит сама. Аккаунт не блокируется навсегда. */
	@Test
	void wrongPasswordsCauseGrowingDelay() {
		var phone = TestClient.newPhone();
		new TestClient(mvc).post("/api/v1/auth/register", registerJson(newInvite(), phone, false));
		var attacker = new TestClient(mvc);

		for (int i = 0; i < 5; i++) {
			assertThat(attacker.post("/api/v1/auth/login", loginJson(phone, "wrong-password")))
				.hasStatus(HttpStatus.UNAUTHORIZED)
				.bodyJson()
				.extractingPath("$.code")
				.isEqualTo("auth.invalid");
		}
		// Теперь не пускает даже верный пароль
		assertThat(attacker.post("/api/v1/auth/login", loginJson(phone, PASSWORD))).hasStatus(HttpStatus.TOO_MANY_REQUESTS)
			.bodyJson()
			.extractingPath("$.retryAfterSeconds")
			.isEqualTo(31);

		clock.advance(Duration.ofSeconds(31));
		assertThat(attacker.post("/api/v1/auth/login", loginJson(phone, PASSWORD))).hasStatusOk();
	}

	@Test
	void unknownPhoneLooksLikeWrongPassword() {
		assertThat(new TestClient(mvc).post("/api/v1/auth/login", loginJson(TestClient.newPhone(), PASSWORD)))
			.hasStatus(HttpStatus.UNAUTHORIZED)
			.bodyJson()
			.extractingPath("$.code")
			.isEqualTo("auth.invalid");
		// То, что телефоном не является, — тот же ответ: по нему не понять, что именно не так
		for (var notPhone : List.of("70012345", "+996", "мой телефон")) {
			assertThat(new TestClient(mvc).post("/api/v1/auth/login", loginJson(notPhone, PASSWORD)))
				.hasStatus(HttpStatus.UNAUTHORIZED)
				.bodyJson()
				.extractingPath("$.code")
				.isEqualTo("auth.invalid");
		}
	}

	/** «Кто я» в панели: сотрудник видит себя; участник и гость для панели — никто. */
	@Test
	void adminMeAnswersOnlyToStaff() {
		var phone = TestClient.newPhone();
		long id = registration.createStaff(null, Role.MANAGER, phone, PASSWORD, Sex.FEMALE);
		var secret = Totp.newSecret();
		users.setTotp(id, protection.seal(secret, UserRepository.totpContext(id)), true);
		var manager = new TestClient(mvc);
		assertThat(manager.post("/api/admin/v1/auth/login", loginJson(phone, PASSWORD, code(secret)))).hasStatusOk();

		assertThat(TestWorld.body(manager.get("/api/admin/v1/auth/me")))
			.isEqualTo("{\"id\":" + id + ",\"role\":\"MANAGER\",\"managesSex\":\"FEMALE\",\"totpSetupRequired\":false}");

		var nobody = "{\"id\":null,\"role\":null,\"managesSex\":null,\"totpSetupRequired\":false}";
		var participant = new TestClient(mvc);
		participant.post("/api/v1/auth/register", registerJson(newInvite(), TestClient.newPhone(), false));
		assertThat(TestWorld.body(participant.get("/api/admin/v1/auth/me"))).isEqualTo(nobody);
		assertThat(TestWorld.body(new TestClient(mvc).get("/api/admin/v1/auth/me"))).isEqualTo(nobody);
	}

	@Test
	void blockedUserLosesSessionAndCannotLogin() {
		var phone = TestClient.newPhone();
		var browser = new TestClient(mvc);
		browser.post("/api/v1/auth/register", registerJson(newInvite(), phone, false));
		var id = users.findByPhoneIndex(protection.index(phone)).orElseThrow().id();

		accounts.block(id, id);

		assertThat(browser.get("/api/v1/consents")).hasStatus(HttpStatus.UNAUTHORIZED);
		assertThat(browser.post("/api/v1/auth/login", loginJson(phone, PASSWORD))).hasStatus(HttpStatus.UNAUTHORIZED);
	}

	@Test
	void changingPasswordKeepsThisSessionAndClosesOthers() {
		var phone = TestClient.newPhone();
		var phoneBrowser = new TestClient(mvc);
		phoneBrowser.post("/api/v1/auth/register", registerJson(newInvite(), phone, false));
		var laptop = new TestClient(mvc);
		laptop.post("/api/v1/auth/login", loginJson(phone, PASSWORD));

		assertThat(laptop.post("/api/v1/auth/password",
				"{\"currentPassword\":\"nope-nope-1\",\"newPassword\":\"brand-new-pass-2\"}"))
			.hasStatus(HttpStatus.UNPROCESSABLE_CONTENT);
		assertThat(laptop.post("/api/v1/auth/password",
				"{\"currentPassword\":\"" + PASSWORD + "\",\"newPassword\":\"brand-new-pass-2\"}"))
			.hasStatus(HttpStatus.NO_CONTENT);

		assertThat(laptop.get("/api/v1/consents")).hasStatusOk();
		assertThat(phoneBrowser.get("/api/v1/consents")).hasStatus(HttpStatus.UNAUTHORIZED);
		assertThat(phoneBrowser.post("/api/v1/auth/login", loginJson(phone, "brand-new-pass-2"))).hasStatusOk();
		// Смена пароля участника записана в журнал один раз: неудачная попытка следа не оставляет
		assertThat(jdbc.sql("select count(*) from audit_log where actor_id = :id and action = 'user.password_changed'")
			.param("id", users.findByPhoneIndex(protection.index(phone)).orElseThrow().id())
			.query(Long.class)
			.single()).isEqualTo(1);
	}

	@Test
	void participantCannotUseManagerPanelAndViceVersa() {
		var phone = TestClient.newPhone();
		var participant = new TestClient(mvc);
		participant.post("/api/v1/auth/register", registerJson(newInvite(), phone, false));

		assertThat(participant.get("/api/admin/v1/invites")).hasStatus(HttpStatus.FORBIDDEN);
		// Аккаунт участника в панели менеджера «не существует»
		assertThat(new TestClient(mvc).post("/api/admin/v1/auth/login", loginJson(phone, PASSWORD)))
			.hasStatus(HttpStatus.UNAUTHORIZED);

		var managerPhone = TestClient.newPhone();
		registration.createStaff(null, Role.MANAGER, managerPhone, PASSWORD, Sex.FEMALE);
		assertThat(new TestClient(mvc).post("/api/v1/auth/login", loginJson(managerPhone, PASSWORD)))
			.hasStatus(HttpStatus.UNAUTHORIZED);
	}

	/** Менеджер: пароль → настройка кода → вход с кодом. До кода панель закрыта. */
	@Test
	void managerMustSetUpSecondStepBeforeUsingPanel() {
		var phone = TestClient.newPhone();
		long chiefId = registration.createStaff(null, Role.CHIEF_MANAGER, phone, PASSWORD, null);
		var browser = new TestClient(mvc);

		assertThat(browser.post("/api/admin/v1/auth/login", loginJson(phone, PASSWORD))).hasStatusOk()
			.bodyJson()
			.extractingPath("$.totpSetupRequired")
			.isEqualTo(true);
		assertThat(browser.post("/api/admin/v1/invites", null)).hasStatus(HttpStatus.FORBIDDEN);

		var setup = browser.post("/api/admin/v1/auth/totp", null);
		assertThat(setup).hasStatusOk();
		var secret = jsonField(setup.getResponse(), "secret");
		// Ссылка для приложения с кодами: из неё страница рисует QR-код. В подписи номер, а не телефон
		assertThat(jsonField(setup.getResponse(), "uri"))
			.isEqualTo("otpauth://totp/Kismet%3Amanager-" + chiefId + "?secret=" + secret + "&issuer=Kismet");
		assertThat(browser.post("/api/admin/v1/auth/totp/confirm", "{\"code\":\"000000\"}"))
			.hasStatus(HttpStatus.UNPROCESSABLE_CONTENT);
		assertThat(browser.post("/api/admin/v1/auth/totp/confirm", "{\"code\":\"" + code(secret) + "\"}"))
			.hasStatus(HttpStatus.NO_CONTENT);
		// Неполный вход закрыт
		assertThat(browser.post("/api/admin/v1/invites", null)).hasStatus(HttpStatus.UNAUTHORIZED);

		// Теперь пароля мало
		assertThat(browser.post("/api/admin/v1/auth/login", loginJson(phone, PASSWORD))).hasStatus(HttpStatus.UNAUTHORIZED)
			.bodyJson()
			.extractingPath("$.code")
			.isEqualTo("auth.totp_required");
		assertThat(browser.post("/api/admin/v1/auth/login", loginJson(phone, PASSWORD, code(secret)))).hasStatusOk()
			.bodyJson()
			.extractingPath("$.role")
			.isEqualTo("CHIEF_MANAGER");

		// Главный создаёт код приглашения и менеджера
		var invite = browser.post("/api/admin/v1/invites", null);
		assertThat(invite).hasStatus(HttpStatus.CREATED);
		assertThat(jsonField(invite.getResponse(), "code")).matches("[A-Z2-9]{8}");
		var managerPhone = TestClient.newPhone();
		assertThat(browser.post("/api/admin/v1/managers",
				"{\"phone\":\"" + managerPhone + "\",\"password\":\"" + PASSWORD + "\",\"managesSex\":\"FEMALE\"}"))
			.hasStatus(HttpStatus.CREATED);
		assertThat(browser.get("/api/admin/v1/managers")).hasStatusOk();
		assertThat(jdbc.sql("select count(*) from audit_log where actor_id = :id and action = 'staff.created'")
			.param("id", chiefId)
			.query(Long.class)
			.single()).isEqualTo(1);
	}

	/** Первый пароль менеджеру задаёт главный. Менеджер заменяет его своим — и главный его больше не знает. */
	@Test
	void managerChangesOwnPassword() {
		var phone = TestClient.newPhone();
		long id = registration.createStaff(null, Role.MANAGER, phone, PASSWORD, Sex.FEMALE);
		var secret = Totp.newSecret();
		users.setTotp(id, protection.seal(secret, UserRepository.totpContext(id)), true);
		var office = new TestClient(mvc);
		var home = new TestClient(mvc);
		assertThat(office.post("/api/admin/v1/auth/login", loginJson(phone, PASSWORD, code(secret)))).hasStatusOk();
		assertThat(home.post("/api/admin/v1/auth/login", loginJson(phone, PASSWORD, code(secret)))).hasStatusOk();

		assertThat(office.post("/api/admin/v1/auth/password",
				"{\"currentPassword\":\"nope-nope-nope-1\",\"newPassword\":\"my-own-password-2\"}"))
			.hasStatus(HttpStatus.UNPROCESSABLE_CONTENT)
			.bodyJson()
			.extractingPath("$.code")
			.isEqualTo("password.wrong");
		// Для менеджера пароль длиннее, чем для участника: не короче 10 знаков
		assertThat(office.post("/api/admin/v1/auth/password",
				"{\"currentPassword\":\"" + PASSWORD + "\",\"newPassword\":\"short-1\"}"))
			.hasStatus(HttpStatus.UNPROCESSABLE_CONTENT)
			.bodyJson()
			.extractingPath("$.code")
			.isEqualTo("validation.failed");
		assertThat(office.post("/api/admin/v1/auth/password",
				"{\"currentPassword\":\"" + PASSWORD + "\",\"newPassword\":\"my-own-password-2\"}"))
			.hasStatus(HttpStatus.NO_CONTENT);

		// Вход, с которого меняли, остаётся; остальные закрыты
		assertThat(office.get("/api/admin/v1/invites")).hasStatusOk();
		assertThat(home.get("/api/admin/v1/invites")).hasStatus(HttpStatus.UNAUTHORIZED);
		assertThat(home.post("/api/admin/v1/auth/login", loginJson(phone, PASSWORD, code(secret))))
			.hasStatus(HttpStatus.UNAUTHORIZED);
		assertThat(home.post("/api/admin/v1/auth/login", loginJson(phone, "my-own-password-2", code(secret))))
			.hasStatusOk();
		assertThat(jdbc.sql("select count(*) from audit_log where actor_id = :id and action = 'staff.password_changed'")
			.param("id", id)
			.query(Long.class)
			.single()).isEqualTo(1);
	}

	/** Пока второй шаг входа не настроен, сменить пароль нельзя: вход неполный. */
	@Test
	void passwordChangeNeedsFullStaffLogin() {
		var phone = TestClient.newPhone();
		registration.createStaff(null, Role.MANAGER, phone, PASSWORD, Sex.MALE);
		var browser = new TestClient(mvc);
		assertThat(browser.post("/api/admin/v1/auth/login", loginJson(phone, PASSWORD))).hasStatusOk();

		assertThat(browser.post("/api/admin/v1/auth/password",
				"{\"currentPassword\":\"" + PASSWORD + "\",\"newPassword\":\"my-own-password-2\"}"))
			.hasStatus(HttpStatus.FORBIDDEN);
		// И участник своим адресом пароль менеджера не меняет — и наоборот
		assertThat(new TestClient(mvc).post("/api/admin/v1/auth/password",
				"{\"currentPassword\":\"" + PASSWORD + "\",\"newPassword\":\"my-own-password-2\"}"))
			.hasStatus(HttpStatus.UNAUTHORIZED);
	}

	@Test
	void ordinaryManagerCannotCreateManagers() {
		var phone = TestClient.newPhone();
		long id = registration.createStaff(null, Role.MANAGER, phone, PASSWORD, Sex.MALE);
		var secret = Totp.newSecret();
		users.setTotp(id, protection.seal(secret, UserRepository.totpContext(id)), true);
		var browser = new TestClient(mvc);
		assertThat(browser.post("/api/admin/v1/auth/login", loginJson(phone, PASSWORD, code(secret)))).hasStatusOk();

		assertThat(browser.post("/api/admin/v1/invites", null)).hasStatus(HttpStatus.CREATED);
		assertThat(browser.get("/api/admin/v1/managers")).hasStatus(HttpStatus.FORBIDDEN);
		assertThat(browser.post("/api/admin/v1/managers",
				"{\"phone\":\"" + TestClient.newPhone() + "\",\"password\":\"" + PASSWORD + "\",\"managesSex\":\"MALE\"}"))
			.hasStatus(HttpStatus.FORBIDDEN);
	}

	@Test
	void writeWithoutCsrfTokenIsRejected() {
		assertThat(mvc.post().uri("/api/v1/auth/login").contentType("application/json").content(loginJson("0700123456", "x")))
			.hasStatus(HttpStatus.FORBIDDEN);
	}

	private String newInvite() {
		long creator = registration.createStaff(null, Role.MANAGER, TestClient.newPhone(), PASSWORD, Sex.MALE);
		var now = OffsetDateTime.now(clock);
		return invites.create(creator, now, now.plusDays(30));
	}

	private String expiredInvite() {
		long creator = registration.createStaff(null, Role.MANAGER, TestClient.newPhone(), PASSWORD, Sex.MALE);
		var now = OffsetDateTime.now(clock);
		return invites.create(creator, now.minusDays(31), now.minusDays(1));
	}

	private String code(String secret) {
		return Totp.code(secret, clock.instant().getEpochSecond() / 30);
	}

	static String registerJson(String invite, String phone, boolean forRelative) {
		return """
				{"inviteCode":"%s","phone":"%s","password":"%s","forRelative":%s,"adult":true,"notMarried":true,"consents":["PROFILE"]}"""
			.formatted(invite, phone, PASSWORD, forRelative);
	}

	private static String loginJson(String phone, String password) {
		return "{\"phone\":\"%s\",\"password\":\"%s\"}".formatted(phone, password);
	}

	private static String loginJson(String phone, String password, String code) {
		return "{\"phone\":\"%s\",\"password\":\"%s\",\"code\":\"%s\"}".formatted(phone, password, code);
	}

	private static String jsonField(org.springframework.mock.web.MockHttpServletResponse response, String field) {
		try {
			var matcher = java.util.regex.Pattern.compile("\"" + field + "\":\"([^\"]+)\"").matcher(response.getContentAsString());
			assertThat(matcher.find()).isTrue();
			return matcher.group(1);
		}
		catch (java.io.UnsupportedEncodingException e) {
			throw new IllegalStateException(e);
		}
	}

}
