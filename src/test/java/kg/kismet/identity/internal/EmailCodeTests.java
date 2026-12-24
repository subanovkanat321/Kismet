package kg.kismet.identity.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HexFormat;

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

/**
 * Код из письма при регистрации: без него аккаунт не создаётся, подобрать его перебором нельзя,
 * а нашими письмами нельзя завалить чужой ящик.
 */
@IntegrationTest
class EmailCodeTests {

	/** Название сервиса, как его видит приложение (brand.yaml). */
	@Value("${kismet.brand}")
	String brand;

	private static final String PASSWORD = TestWorld.PASSWORD;

	@Autowired
	TestWorld world;

	@Autowired
	TestMailbox mailbox;

	@Autowired
	MutableClock clock;

	@Autowired
	JdbcClient jdbc;

	/** Человек, который заполнил форму регистрации, но ещё не ввёл код. */
	private record Applicant(TestClient browser, String invite, String email, String phone) {

		MvcTestResult askCode() {
			return browser.post("/api/v1/auth/register/code", TestWorld.registerJson(invite, email, phone, PASSWORD, false, null));
		}

		MvcTestResult register(String emailCode) {
			return browser.post("/api/v1/auth/register", TestWorld.registerJson(invite, email, phone, PASSWORD, false, emailCode));
		}

	}

	private Applicant applicant() {
		return new Applicant(world.browser(), world.invite(), TestClient.newEmail(), TestClient.newPhone());
	}

	@Test
	void accountIsCreatedOnlyWithCodeFromLetter() {
		var applicant = applicant();
		assertThat(applicant.askCode()).hasStatus(HttpStatus.NO_CONTENT);
		var code = mailbox.code(applicant.email());

		// Без кода и с чужими цифрами — отказ; приглашение при этом не тратится
		refused(applicant.browser().post("/api/v1/auth/register",
				TestWorld.registerJson(applicant.invite(), applicant.email(), applicant.phone(), PASSWORD, false, null)),
				HttpStatus.UNPROCESSABLE_CONTENT, "email.code_invalid");
		refused(applicant.register(other(code)), HttpStatus.UNPROCESSABLE_CONTENT, "email.code_invalid");
		assertThat(applicant.browser().get("/api/v1/auth/me")).bodyJson().extractingPath("$.role").isNull();

		// Код из письма копируют с пробелом посередине — это тот же код
		assertThat(applicant.register(code.substring(0, 3) + " " + code.substring(3))).hasStatus(HttpStatus.CREATED);
		assertThat(applicant.browser().get("/api/v1/auth/me")).bodyJson().extractingPath("$.role").isEqualTo("PARTICIPANT");
	}

	/** Шесть цифр нельзя подобрать перебором: после пяти ошибок код гаснет, даже верный. Новый — работает. */
	@Test
	void codeDiesAfterFiveWrongTries() {
		var applicant = applicant();
		assertThat(applicant.askCode()).hasStatus(HttpStatus.NO_CONTENT);
		var code = mailbox.code(applicant.email());

		for (int i = 0; i < EmailCodes.MAX_ATTEMPTS; i++) {
			refused(applicant.register(other(code)), HttpStatus.UNPROCESSABLE_CONTENT, "email.code_invalid");
		}
		refused(applicant.register(code), HttpStatus.UNPROCESSABLE_CONTENT, "email.code_invalid");

		clock.advance(EmailCodes.PAUSE.plusSeconds(1));
		assertThat(applicant.askCode()).hasStatus(HttpStatus.NO_CONTENT);
		assertThat(applicant.register(mailbox.code(applicant.email()))).hasStatus(HttpStatus.CREATED);
	}

	/** Код действует 15 минут: за секунду до срока ещё подходит, через секунду после — уже нет. */
	@Test
	void codeExpires() {
		var inTime = applicant();
		var late = applicant();
		assertThat(inTime.askCode()).hasStatus(HttpStatus.NO_CONTENT);
		assertThat(late.askCode()).hasStatus(HttpStatus.NO_CONTENT);
		var codeInTime = mailbox.code(inTime.email());
		var codeLate = mailbox.code(late.email());

		clock.advance(EmailCodes.VALID_FOR.minusSeconds(1));
		assertThat(inTime.register(codeInTime)).hasStatus(HttpStatus.CREATED);

		clock.advance(Duration.ofSeconds(2));
		refused(late.register(codeLate), HttpStatus.UNPROCESSABLE_CONTENT, "email.code_invalid");
	}

	/** Чужой ящик нашими письмами не завалить: новое письмо — через минуту, и не больше пяти в час. */
	@Test
	void lettersToOneAddressArePacedAndLimitedPerHour() {
		var applicant = applicant();
		assertThat(applicant.askCode()).hasStatus(HttpStatus.NO_CONTENT);
		var first = mailbox.code(applicant.email());

		var tooSoon = applicant.askCode();
		refused(tooSoon, HttpStatus.TOO_MANY_REQUESTS, "email.too_many");
		assertThat(tooSoon).bodyJson().extractingPath("$.retryAfterSeconds").isEqualTo(61);
		assertThat(mailbox.count(applicant.email())).isEqualTo(1);

		for (int letter = 2; letter <= EmailCodes.MAX_PER_HOUR; letter++) {
			clock.advance(EmailCodes.PAUSE.plusSeconds(1));
			assertThat(applicant.askCode()).as("письмо № %d", letter).hasStatus(HttpStatus.NO_CONTENT);
		}
		var last = mailbox.code(applicant.email());
		assertThat(mailbox.count(applicant.email())).isEqualTo(EmailCodes.MAX_PER_HOUR);

		// Шестое за час — нет, хотя минута прошла. Сервер говорит, сколько ждать: до конца этого часа
		clock.advance(EmailCodes.PAUSE.plusSeconds(1));
		var sixth = applicant.askCode();
		refused(sixth, HttpStatus.TOO_MANY_REQUESTS, "email.too_many");
		int secondsLeft = 3600 - EmailCodes.MAX_PER_HOUR * (int) EmailCodes.PAUSE.plusSeconds(1).toSeconds();
		assertThat(sixth).bodyJson().extractingPath("$.retryAfterSeconds").isEqualTo(secondsLeft + 1);
		assertThat(mailbox.count(applicant.email())).isEqualTo(EmailCodes.MAX_PER_HOUR);

		// Новый код отменяет прежние: действует только код из последнего письма
		if (!first.equals(last)) {
			refused(applicant.register(first), HttpStatus.UNPROCESSABLE_CONTENT, "email.code_invalid");
		}
		assertThat(applicant.register(last)).hasStatus(HttpStatus.CREATED);
	}

	/** Час прошёл — счёт писем на адрес начинается заново. */
	@Test
	void hourlyLimitStartsOverAfterAnHour() {
		var applicant = applicant();
		for (int letter = 1; letter <= EmailCodes.MAX_PER_HOUR; letter++) {
			assertThat(applicant.askCode()).hasStatus(HttpStatus.NO_CONTENT);
			clock.advance(EmailCodes.PAUSE.plusSeconds(1));
		}
		refused(applicant.askCode(), HttpStatus.TOO_MANY_REQUESTS, "email.too_many");

		clock.advance(Duration.ofHours(1));

		assertThat(applicant.askCode()).hasStatus(HttpStatus.NO_CONTENT);
		assertThat(mailbox.count(applicant.email())).isEqualTo(EmailCodes.MAX_PER_HOUR + 1);
	}

	/** По одному приглашению нельзя разослать письма кому угодно: не больше десяти. Само приглашение при этом живо. */
	@Test
	void oneInviteSendsAtMostTenLetters() {
		var first = applicant();
		assertThat(first.askCode()).hasStatus(HttpStatus.NO_CONTENT);
		for (int letter = 2; letter <= InviteRepository.MAX_CODES; letter++) {
			var next = new Applicant(world.browser(), first.invite(), TestClient.newEmail(), TestClient.newPhone());
			assertThat(next.askCode()).as("письмо № %d", letter).hasStatus(HttpStatus.NO_CONTENT);
		}

		var eleventh = new Applicant(world.browser(), first.invite(), TestClient.newEmail(), TestClient.newPhone());
		refused(eleventh.askCode(), HttpStatus.TOO_MANY_REQUESTS, "email.too_many");
		assertThat(mailbox.count(eleventh.email())).isZero();

		assertThat(first.register(mailbox.code(first.email()))).hasStatus(HttpStatus.CREATED);
	}

	/** Почта не работает — человек слышит это прямо, а неотправленное письмо не идёт ни в один счёт. */
	@Test
	void failedLetterIsReportedAndCostsNothing() {
		var applicant = applicant();

		mailbox.broken(true);
		try {
			refused(applicant.askCode(), HttpStatus.SERVICE_UNAVAILABLE, "mail.unavailable");
		}
		finally {
			mailbox.broken(false);
		}

		// Минуту ждать не нужно: письма не было
		assertThat(applicant.askCode()).hasStatus(HttpStatus.NO_CONTENT);
		assertThat(jdbc.sql("select codes_sent from invites where code = :code")
			.param("code", applicant.invite())
			.query(Integer.class)
			.single()).isEqualTo(1);
		assertThat(applicant.register(mailbox.code(applicant.email()))).hasStatus(HttpStatus.CREATED);
	}

	/**
	 * Повторное письмо не ушло — код из первого письма, которое у человека уже на руках, продолжает
	 * действовать, и попытки ввода считаются дальше, а не заново.
	 */
	@Test
	void failedResendKeepsEarlierCodeAndItsTries() {
		var lucky = applicant();
		assertThat(lucky.askCode()).hasStatus(HttpStatus.NO_CONTENT);
		var code = mailbox.code(lucky.email());
		failedResend(lucky);
		assertThat(lucky.register(code)).hasStatus(HttpStatus.CREATED);

		var careless = applicant();
		assertThat(careless.askCode()).hasStatus(HttpStatus.NO_CONTENT);
		var second = mailbox.code(careless.email());
		refused(careless.register(other(second)), HttpStatus.UNPROCESSABLE_CONTENT, "email.code_invalid");
		failedResend(careless);
		// Одна попытка была до сбоя, четыре после — всего пять, и код мёртв
		for (int attempt = 0; attempt < 4; attempt++) {
			refused(careless.register(other(second)), HttpStatus.UNPROCESSABLE_CONTENT, "email.code_invalid");
		}
		refused(careless.register(second), HttpStatus.UNPROCESSABLE_CONTENT, "email.code_invalid");
	}

	private void failedResend(Applicant applicant) {
		clock.advance(EmailCodes.PAUSE.plusSeconds(1));
		mailbox.broken(true);
		try {
			refused(applicant.askCode(), HttpStatus.SERVICE_UNAVAILABLE, "mail.unavailable");
		}
		finally {
			mailbox.broken(false);
		}
	}

	/** Письмо приходит на языке сайта и говорит то, что делает код: срок 15 минут. */
	@Test
	void letterIsInLanguageOfTheSite() {
		var russian = applicant();
		assertThat(russian.askCode()).hasStatus(HttpStatus.NO_CONTENT);
		var letter = mailbox.next(russian.email());
		assertThat(letter.subject()).isEqualTo(brand + ": код подтверждения");
		assertThat(letter.text()).contains("Код действует 15 минут").containsPattern("подтверждения: \\d{6}\\n");

		var kyrgyz = applicant();
		var form = TestWorld.registerJson(kyrgyz.invite(), kyrgyz.email(), kyrgyz.phone(), PASSWORD, false, null);
		assertThat(kyrgyz.browser().post("/api/v1/auth/register/code", form.replace("}", ",\"language\":\"ky\"}")))
			.hasStatus(HttpStatus.NO_CONTENT);
		letter = mailbox.next(kyrgyz.email());
		assertThat(letter.subject()).isEqualTo(brand + ": ырастоо коду");
		assertThat(letter.text()).contains("Код 15 мүнөт жарактуу").containsPattern("кодуңуз: \\d{6}\\n");
	}

	/** У каждого назначения свой код: код для смены пароля не подтверждает почту при регистрации. */
	@Test
	void resetCodeDoesNotConfirmEmailAtRegistration() {
		var person = world.participant();
		assertThat(world.browser().post("/api/v1/auth/reset/code", "{\"email\":\"" + person.email() + "\"}"))
			.hasStatus(HttpStatus.NO_CONTENT);
		var resetCode = mailbox.code(person.email());

		var applicant = new Applicant(world.browser(), world.invite(), person.email(), TestClient.newPhone());
		refused(applicant.register(resetCode), HttpStatus.UNPROCESSABLE_CONTENT, "email.code_invalid");

		// Сам код при этом цел: своё дело — смену пароля — он делает
		assertThat(world.browser().post("/api/v1/auth/reset",
				"{\"email\":\"%s\",\"code\":\"%s\",\"newPassword\":\"brand-new-password\"}".formatted(person.email(), resetCode)))
			.hasStatus(HttpStatus.NO_CONTENT);
	}

	/** В таблице кодов нет ни самого кода, ни адреса — только отпечатки. */
	@Test
	void pendingCodeIsStoredOnlyAsFingerprint() {
		var applicant = applicant();
		assertThat(applicant.askCode()).hasStatus(HttpStatus.NO_CONTENT);
		var code = mailbox.code(applicant.email());

		var stored = jdbc.sql("select string_agg(encode(key, 'hex') || encode(code_hash, 'hex'), ' ') from email_codes")
			.query(String.class)
			.single();
		assertThat(stored).isNotBlank().doesNotContain(hex(code)).doesNotContain(hex(applicant.email()));
	}

	private static String hex(String text) {
		return HexFormat.of().formatHex(text.getBytes(StandardCharsets.UTF_8));
	}

	/** Шесть цифр, заведомо не равные коду из письма. */
	private static String other(String code) {
		return code.equals("000000") ? "111111" : "000000";
	}

	private static void refused(MvcTestResult result, HttpStatus status, String code) {
		assertThat(result).hasStatus(status).bodyJson().extractingPath("$.code").isEqualTo(code);
	}

}
