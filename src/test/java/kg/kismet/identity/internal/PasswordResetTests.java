package kg.kismet.identity.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

import kg.kismet.IntegrationTest;
import kg.kismet.MutableClock;
import kg.kismet.TestClient;
import kg.kismet.TestMailbox;
import kg.kismet.TestWorld;
import kg.kismet.identity.Accounts;
import kg.kismet.shared.Sex;

/** Забытый пароль: код приходит на почту, с ним человек сам задаёт новый пароль. */
@IntegrationTest
class PasswordResetTests {

	/** Название сервиса, как его видит приложение (brand.yaml). */
	@Value("${kismet.brand}")
	String brand;

	private static final String NEW_PASSWORD = "brand-new-password";

	@Autowired
	TestWorld world;

	@Autowired
	TestMailbox mailbox;

	@Autowired
	Accounts accounts;

	@Autowired
	MutableClock clock;

	@Autowired
	JdbcClient jdbc;

	@Test
	void personGetsCodeByEmailAndSetsNewPassword() {
		var person = world.withFilledProfile(Sex.FEMALE, 2);

		assertThat(askCode(person.email())).hasStatus(HttpStatus.NO_CONTENT);
		var letter = mailbox.next(person.email());
		assertThat(letter.subject()).isEqualTo(brand + ": код для смены пароля");
		var code = letter.text().replaceAll("(?s).*пароля: (\\d{6})\\n.*", "$1");

		refused(reset(person.email(), other(code), NEW_PASSWORD), "reset.invalid");
		// Код из письма копируют с пробелом посередине — это тот же код
		assertThat(reset(person.email(), code.substring(0, 3) + " " + code.substring(3), NEW_PASSWORD))
			.hasStatus(HttpStatus.NO_CONTENT);

		// Старый вход закрыт, старый пароль не подходит, новый — подходит; код одноразовый
		assertThat(person.browser().get("/api/v1/profiles")).hasStatus(HttpStatus.UNAUTHORIZED);
		assertThat(world.browser().post("/api/v1/auth/login", TestWorld.loginJson(person.email(), TestWorld.PASSWORD)))
			.hasStatus(HttpStatus.UNAUTHORIZED);
		refused(reset(person.email(), code, "another-new-password"), "reset.invalid");
		var again = world.browser();
		assertThat(again.post("/api/v1/auth/login", TestWorld.loginJson(person.email(), NEW_PASSWORD))).hasStatusOk();

		// Человек видит в кабинете, что пароль сменили по коду: если это был не он, он узнает
		assertThat(TestWorld.body(again.get("/api/v1/notifications"))).contains("password.reset_by_code");
		assertThat(audited(person.userId(), "password.reset")).isEqualTo(1);
	}

	/**
	 * По ответам не узнать, зарегистрирован ли адрес: просьба о коде заканчивается одинаково, а письмо
	 * уходит только хозяину действующего аккаунта.
	 */
	@Test
	void unknownAndBlockedAddressesGetSameAnswerButNoLetter() {
		var known = world.participant();
		var blocked = world.participant();
		accounts.block(blocked.userId(), blocked.userId());
		var unknown = TestClient.newEmail();

		for (var email : List.of(unknown, blocked.email(), known.email())) {
			assertThat(askCode(email)).hasStatus(HttpStatus.NO_CONTENT);
		}
		// Письмо знакомому адресу дошло — значит, и остальные уже ушли бы, будь они
		mailbox.code(known.email());
		assertThat(mailbox.count(unknown)).isZero();
		assertThat(mailbox.count(blocked.email())).isEqualTo(1); // только письмо регистрации

		refused(reset(unknown, "123456", NEW_PASSWORD), "reset.invalid");
		// Правило «не чаще раза в минуту» — тоже одинаковое для всех трёх
		for (var email : List.of(unknown, blocked.email(), known.email())) {
			assertThat(askCode(email)).hasStatus(HttpStatus.TOO_MANY_REQUESTS)
				.bodyJson()
				.extractingPath("$.code")
				.isEqualTo("email.too_many");
		}
		// А то, что почтой не является, — ошибка формы
		assertThat(askCode("not-an-email")).hasStatus(HttpStatus.UNPROCESSABLE_CONTENT)
			.bodyJson()
			.extractingPath("$.code")
			.isEqualTo("email.invalid");
	}

	@Test
	void codeExpiresIn15MinutesAndDiesAfterFiveWrongTries() {
		var expired = world.participant();
		var guessed = world.participant();
		assertThat(askCode(guessed.email())).hasStatus(HttpStatus.NO_CONTENT);
		assertThat(askCode(expired.email())).hasStatus(HttpStatus.NO_CONTENT);
		var guessedCode = mailbox.code(guessed.email());
		var expiredCode = mailbox.code(expired.email());

		for (int i = 0; i < EmailCodes.MAX_ATTEMPTS; i++) {
			refused(reset(guessed.email(), other(guessedCode), NEW_PASSWORD), "reset.invalid");
		}
		refused(reset(guessed.email(), guessedCode, NEW_PASSWORD), "reset.invalid");

		clock.advance(EmailCodes.VALID_FOR.plusSeconds(1));
		refused(reset(expired.email(), expiredCode, NEW_PASSWORD), "reset.invalid");
		// Пароли остались прежними
		for (var person : List.of(guessed, expired)) {
			assertThat(world.browser().post("/api/v1/auth/login", TestWorld.loginJson(person.email(), TestWorld.PASSWORD)))
				.hasStatusOk();
		}
	}

	/** Менеджер меняет забытый пароль так же, по письму. Но пароль ему нужен длиннее — и сайт говорит об этом прямо. */
	@Test
	void managerResetsPasswordByEmailAndNeedsLongPassword() {
		var manager = world.manager(Sex.FEMALE);
		assertThat(askCode(manager.email())).hasStatus(HttpStatus.NO_CONTENT);
		var code = mailbox.code(manager.email());

		refused(reset(manager.email(), code, "only8chr"), "password.staff_too_short");
		// Отказ из-за длины код не гасит
		assertThat(reset(manager.email(), code, "long-enough-password")).hasStatus(HttpStatus.NO_CONTENT);

		assertThat(manager.browser().get("/api/admin/v1/invites")).hasStatus(HttpStatus.UNAUTHORIZED);
		assertThat(world.browser().post("/api/admin/v1/auth/login", TestWorld.loginJson(manager.email(), "long-enough-password")))
			.hasStatusOk();
		assertThat(audited(manager.userId(), "staff.password_reset")).isEqualTo(1);
		assertThat(audited(manager.userId(), "password.reset")).isZero();
	}

	/** Два запроса с одним верным кодом в одну секунду: пароль меняет один, второй получает отказ. */
	@Test
	void sameCodeUsedTwiceAtOnceWorksOnce() throws Exception {
		var person = world.participant();
		assertThat(askCode(person.email())).hasStatus(HttpStatus.NO_CONTENT);
		var code = mailbox.code(person.email());
		var start = new CountDownLatch(1);
		Callable<Integer> attempt = () -> {
			var browser = world.browser();
			browser.get("/api/v1/auth/me");
			start.await();
			return browser.post("/api/v1/auth/reset", resetJson(person.email(), code, NEW_PASSWORD)).getResponse().getStatus();
		};

		try (var pool = Executors.newFixedThreadPool(2)) {
			var first = pool.submit(attempt);
			var second = pool.submit(attempt);
			start.countDown();

			assertThat(List.of(first.get(), second.get())).containsExactlyInAnyOrder(HttpStatus.NO_CONTENT.value(),
					HttpStatus.UNPROCESSABLE_CONTENT.value());
		}
		assertThat(audited(person.userId(), "password.reset")).isEqualTo(1);
	}

	private MvcTestResult askCode(String email) {
		return world.browser().post("/api/v1/auth/reset/code", "{\"email\":\"" + email + "\"}");
	}

	private MvcTestResult reset(String email, String code, String newPassword) {
		return world.browser().post("/api/v1/auth/reset", resetJson(email, code, newPassword));
	}

	private static String resetJson(String email, String code, String newPassword) {
		return "{\"email\":\"%s\",\"code\":\"%s\",\"newPassword\":\"%s\"}".formatted(email, code, newPassword);
	}

	private static void refused(MvcTestResult result, String code) {
		assertThat(result).hasStatus(HttpStatus.UNPROCESSABLE_CONTENT).bodyJson().extractingPath("$.code").isEqualTo(code);
	}

	/** Шесть цифр, заведомо не равные коду из письма. */
	private static String other(String code) {
		return code.equals("000000") ? "111111" : "000000";
	}

	private long audited(long actorId, String action) {
		return jdbc.sql("select count(*) from audit_log where actor_id = :id and action = :action")
			.param("id", actorId)
			.param("action", action)
			.query(Long.class)
			.single();
	}

}
