package kg.kismet.identity.internal;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;

import kg.kismet.IntegrationTest;
import kg.kismet.PasswordWorkProbe;
import kg.kismet.TestClient;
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

	@Test
	void registrationHashesPasswordOnlyWithValidInviteAndOutsideTransaction() {
		int total = bcrypt.total();
		int inside = bcrypt.insideTransaction();

		assertThat(world.browser().post("/api/v1/auth/register", """
				{"inviteCode":"NOSUCHCODE","phone":"%s","password":"%s","forRelative":false,"adult":true,"notMarried":true,"consents":["PROFILE"]}"""
			.formatted(TestClient.newPhone(), TestWorld.PASSWORD))).hasStatus(HttpStatus.CONFLICT)
			.bodyJson()
			.extractingPath("$.code")
			.isEqualTo("invite.invalid");
		// Без действующего кода bcrypt не считается вовсе: иначе любой прохожий грузил бы процессор сервера
		assertThat(bcrypt.total()).isEqualTo(total);

		world.participant();
		assertThat(bcrypt.total()).isGreaterThan(total);
		assertThat(bcrypt.insideTransaction()).isEqualTo(inside);
	}

	@Test
	void resetCodeIsIssuedAndCheckedOutsideTransaction() {
		var person = world.participant();
		int inside = bcrypt.insideTransaction();
		var reset = "{\"phone\":\"%s\",\"code\":\"%s\",\"newPassword\":\"brand-new-password\"}";

		var code = TestWorld.text(
				world.chief().browser().post("/api/admin/v1/password-resets", "{\"phone\":\"" + person.phone() + "\"}"), "code");
		// Неверный код, номер, которого нет, и верный код: все три пути считают bcrypt
		assertThat(world.browser().post("/api/v1/auth/reset", reset.formatted(person.phone(), "WRONG123")))
			.hasStatus(HttpStatus.UNPROCESSABLE_CONTENT);
		assertThat(world.browser().post("/api/v1/auth/reset", reset.formatted(TestClient.newPhone(), code)))
			.hasStatus(HttpStatus.UNPROCESSABLE_CONTENT);
		assertThat(world.browser().post("/api/v1/auth/reset", reset.formatted(person.phone(), code))).hasStatus(HttpStatus.NO_CONTENT);

		assertThat(bcrypt.insideTransaction()).isEqualTo(inside);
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
