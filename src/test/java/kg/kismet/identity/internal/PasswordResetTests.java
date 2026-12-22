package kg.kismet.identity.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;

import kg.kismet.IntegrationTest;
import kg.kismet.MutableClock;
import kg.kismet.TestWorld;
import kg.kismet.shared.Sex;

@IntegrationTest
class PasswordResetTests {

	@Autowired
	TestWorld world;

	@Autowired
	MutableClock clock;

	@Test
	void managerIssuesOneTimeCodeAndPersonSetsNewPassword() {
		var person = world.participant();
		var manager = world.manager(Sex.FEMALE);

		var issued = manager.browser().post("/api/admin/v1/password-resets", "{\"phone\":\"" + person.phone() + "\"}");
		assertThat(issued).hasStatusOk();
		var code = TestWorld.text(issued, "code");
		var reset = "{\"phone\":\"%s\",\"code\":\"%s\",\"newPassword\":\"brand-new-password\"}";

		assertThat(world.browser().post("/api/v1/auth/reset", reset.formatted(person.phone(), "WRONG123")))
			.hasStatus(HttpStatus.UNPROCESSABLE_CONTENT)
			.bodyJson()
			.extractingPath("$.code")
			.isEqualTo("reset.invalid");
		assertThat(world.browser().post("/api/v1/auth/reset", reset.formatted(person.phone(), code.toLowerCase())))
			.hasStatus(HttpStatus.NO_CONTENT);

		// Старый вход закрыт, старый пароль не подходит, новый — подходит; код одноразовый
		assertThat(person.browser().get("/api/v1/profiles")).hasStatus(HttpStatus.UNAUTHORIZED);
		assertThat(world.browser().post("/api/v1/auth/login",
				"{\"phone\":\"" + person.phone() + "\",\"password\":\"" + TestWorld.PASSWORD + "\"}"))
			.hasStatus(HttpStatus.UNAUTHORIZED);
		assertThat(world.browser().post("/api/v1/auth/login",
				"{\"phone\":\"" + person.phone() + "\",\"password\":\"brand-new-password\"}"))
			.hasStatusOk();
		assertThat(world.browser().post("/api/v1/auth/reset", reset.formatted(person.phone(), code)))
			.hasStatus(HttpStatus.UNPROCESSABLE_CONTENT);
	}

	@Test
	void codeExpiresIn24HoursAndDiesAfterFiveWrongTries() {
		var manager = world.manager(Sex.MALE);
		var expired = world.participant();
		var guessed = world.participant();
		var reset = "{\"phone\":\"%s\",\"code\":\"%s\",\"newPassword\":\"brand-new-password\"}";
		var guessedCode = TestWorld.text(
				manager.browser().post("/api/admin/v1/password-resets", "{\"phone\":\"" + guessed.phone() + "\"}"), "code");
		var expiredCode = TestWorld.text(
				manager.browser().post("/api/admin/v1/password-resets", "{\"phone\":\"" + expired.phone() + "\"}"), "code");

		for (int i = 0; i < PasswordResetService.MAX_ATTEMPTS; i++) {
			world.browser().post("/api/v1/auth/reset", reset.formatted(guessed.phone(), "AAAAAAA" + i));
		}
		assertThat(world.browser().post("/api/v1/auth/reset", reset.formatted(guessed.phone(), guessedCode)))
			.hasStatus(HttpStatus.UNPROCESSABLE_CONTENT);

		clock.advance(Duration.ofHours(24).plusMinutes(1));
		assertThat(world.browser().post("/api/v1/auth/reset", reset.formatted(expired.phone(), expiredCode)))
			.hasStatus(HttpStatus.UNPROCESSABLE_CONTENT);
	}

	@Test
	void onlyManagerIssuesCodesAndNotForStaff() {
		var person = world.participant();
		var manager = world.manager(Sex.FEMALE);

		assertThat(person.browser().post("/api/admin/v1/password-resets", "{\"phone\":\"" + person.phone() + "\"}"))
			.hasStatus(HttpStatus.FORBIDDEN);
		assertThat(manager.browser().post("/api/admin/v1/password-resets", "{\"phone\":\"" + manager.phone() + "\"}"))
			.hasStatus(HttpStatus.NOT_FOUND);
		assertThat(manager.browser().post("/api/admin/v1/password-resets", "{\"phone\":\"+996700999999\"}"))
			.hasStatus(HttpStatus.NOT_FOUND);
	}

}
