package kg.kismet.identity.internal;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;

import kg.kismet.IntegrationTest;
import kg.kismet.PasswordWorkProbe;
import kg.kismet.TestClient;
import kg.kismet.TestMailbox;
import kg.kismet.TestWorld;

/**
 * Хеш пароля и сверка кода (bcrypt) считаются без транзакции: пока процессор занят, запрос не держит
 * соединение с базой. Регистрация и сброс пароля открыты без входа — на них это вопрос устойчивости
 * сайта, а не только скорости. Почему так проверяем — см. {@link PasswordWorkProbe}.
 */
@IntegrationTest
class PasswordWorkTests {

	@Autowired
	TestWorld world;

	@Autowired
	PasswordWorkProbe bcrypt;

	@Autowired
	TestMailbox mailbox;

	@Test
	void registrationHashesPasswordOnlyWithValidInviteAndOutsideTransaction() {
		int total = bcrypt.total();
		int inside = bcrypt.insideTransaction();

		for (var step : new String[] { "/api/v1/auth/register/code", "/api/v1/auth/register" }) {
			assertThat(world.browser().post(step, TestWorld.registerJson("NOSUCHCODE", TestClient.newEmail(),
					TestClient.newPhone(), TestWorld.PASSWORD, false, "123456"))).hasStatus(HttpStatus.CONFLICT)
				.bodyJson()
				.extractingPath("$.code")
				.isEqualTo("invite.invalid");
		}
		// Без действующего приглашения bcrypt не считается вовсе: иначе любой прохожий грузил бы процессор сервера
		assertThat(bcrypt.total()).isEqualTo(total);

		// И с приглашением — только после верного кода из письма: первый шаг и неверный код bcrypt не трогают
		var invite = world.invite();
		var email = TestClient.newEmail();
		var form = TestWorld.registerJson(invite, email, TestClient.newPhone(), TestWorld.PASSWORD, false, null);
		assertThat(world.browser().post("/api/v1/auth/register/code", form)).hasStatus(HttpStatus.NO_CONTENT);
		var code = mailbox.code(email);
		assertThat(world.browser().post("/api/v1/auth/register",
				form.replace("}", ",\"emailCode\":\"" + (code.equals("000000") ? "111111" : "000000") + "\"}")))
			.hasStatus(HttpStatus.UNPROCESSABLE_CONTENT);
		assertThat(bcrypt.total()).isEqualTo(total);

		world.participant();
		assertThat(bcrypt.total()).isGreaterThan(total);
		assertThat(bcrypt.insideTransaction()).isEqualTo(inside);
	}

	/**
	 * Смена забытого пароля открыта без входа. Хеш пароля считается только после верного кода из письма
	 * и вне транзакции: запросы с неверным кодом не стоят серверу ничего.
	 */
	@Test
	void resetHashesPasswordOnlyAfterRightCodeAndOutsideTransaction() {
		var person = world.participant();
		var reset = "{\"email\":\"%s\",\"code\":\"%s\",\"newPassword\":\"brand-new-password\"}";
		assertThat(world.browser().post("/api/v1/auth/reset/code", "{\"email\":\"" + person.email() + "\"}"))
			.hasStatus(HttpStatus.NO_CONTENT);
		var code = mailbox.code(person.email());
		int total = bcrypt.total();
		int inside = bcrypt.insideTransaction();

		// Неверный код и адрес, которого нет: bcrypt не считается
		assertThat(world.browser().post("/api/v1/auth/reset",
				reset.formatted(person.email(), code.equals("000000") ? "111111" : "000000")))
			.hasStatus(HttpStatus.UNPROCESSABLE_CONTENT);
		assertThat(world.browser().post("/api/v1/auth/reset", reset.formatted(TestClient.newEmail(), code)))
			.hasStatus(HttpStatus.UNPROCESSABLE_CONTENT);
		assertThat(bcrypt.total()).isEqualTo(total);

		assertThat(world.browser().post("/api/v1/auth/reset", reset.formatted(person.email(), code))).hasStatus(HttpStatus.NO_CONTENT);
		assertThat(bcrypt.total()).isEqualTo(total + 1);
		assertThat(bcrypt.insideTransaction()).isEqualTo(inside);
	}

	/**
	 * Вход открыт всем. То, что почтой не является, пароль не сверяет вовсе: скрывать тут нечего.
	 * А адрес без аккаунта сверяется с «пустышкой» — по времени ответа его не отличить от настоящего.
	 */
	@Test
	void loginHashesForUnknownAddressButNotForMalformedOne() {
		int total = bcrypt.total();

		for (var notEmail : new String[] { "not-an-email", "+996700123456" }) {
			assertThat(world.browser().post("/api/v1/auth/login", TestWorld.loginJson(notEmail, TestWorld.PASSWORD)))
				.hasStatus(HttpStatus.UNAUTHORIZED);
		}
		assertThat(bcrypt.total()).isEqualTo(total);

		assertThat(world.browser().post("/api/v1/auth/login", TestWorld.loginJson(TestClient.newEmail(), TestWorld.PASSWORD)))
			.hasStatus(HttpStatus.UNAUTHORIZED);
		assertThat(bcrypt.total()).isEqualTo(total + 1);
	}

	@Test
	void passwordIsCheckedOutsideTransactionWhenChangingItAndDeletingAccount() {
		var person = world.participant();
		int inside = bcrypt.insideTransaction();

		assertThat(person.browser().post("/api/v1/auth/password", """
				{"currentPassword":"%s","newPassword":"another-good-password"}""".formatted(TestWorld.PASSWORD)))
			.hasStatus(HttpStatus.NO_CONTENT);
		assertThat(person.browser().post("/api/v1/auth/account/delete", "{\"password\":\"another-good-password\"}"))
			.hasStatus(HttpStatus.NO_CONTENT);

		assertThat(bcrypt.insideTransaction()).isEqualTo(inside);
	}

}
