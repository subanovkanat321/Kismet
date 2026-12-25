package kg.kismet.identity.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;

import kg.kismet.IntegrationTest;
import kg.kismet.TestClient;
import kg.kismet.TestMailbox;
import kg.kismet.TestWorld;

/**
 * Язык, на котором человек пользуется сайтом, хранится в аккаунте: на нём сервер пишет письмо,
 * которое отправляет сам («В кабинете есть новости»).
 */
@IntegrationTest
class LanguageTests {

	@Autowired
	TestWorld world;

	@Autowired
	TestMailbox mailbox;

	@Test
	void languageOfRegistrationIsRemembered() {
		// Форма без языка — по-русски
		var russian = world.participant();
		assertThat(russian.browser().get("/api/v1/auth/me")).bodyJson().extractingPath("$.language").isEqualTo("ru");

		var browser = world.browser();
		var invite = world.invite();
		var email = TestClient.newEmail();
		var phone = TestClient.newPhone();
		assertThat(browser.post("/api/v1/auth/register/code", kyrgyz(TestWorld.registerJson(invite, email, phone,
				TestWorld.PASSWORD, false, null))))
			.hasStatus(HttpStatus.NO_CONTENT);
		var created = browser.post("/api/v1/auth/register", kyrgyz(TestWorld.registerJson(invite, email, phone,
				TestWorld.PASSWORD, false, mailbox.code(email))));

		assertThat(created).hasStatus(HttpStatus.CREATED).bodyJson().extractingPath("$.language").isEqualTo("ky");
		assertThat(browser.get("/api/v1/auth/me")).bodyJson().extractingPath("$.language").isEqualTo("ky");
		// Язык — у аккаунта, а не у этого устройства: вход с другого говорит то же
		assertThat(world.browser().post("/api/v1/auth/login", TestWorld.loginJson(email, TestWorld.PASSWORD)))
			.hasStatusOk()
			.bodyJson()
			.extractingPath("$.language")
			.isEqualTo("ky");
	}

	@Test
	void siteTellsTheServerWhenLanguageChanges() {
		var person = world.participant();

		assertThat(person.browser().put("/api/v1/auth/language", "{\"language\":\"ky\"}"))
			.hasStatus(HttpStatus.NO_CONTENT);
		assertThat(person.browser().get("/api/v1/auth/me")).bodyJson().extractingPath("$.language").isEqualTo("ky");

		// Языков два. Другое значение не принимается, и прежнее остаётся
		for (var body : List.of("{\"language\":\"en\"}", "{\"language\":\"kyr\"}", "{\"language\":\"\"}", "{}")) {
			assertThat(person.browser().put("/api/v1/auth/language", body)).hasStatus(HttpStatus.UNPROCESSABLE_CONTENT);
		}
		assertThat(person.browser().get("/api/v1/auth/me")).bodyJson().extractingPath("$.language").isEqualTo("ky");

		assertThat(person.browser().put("/api/v1/auth/language", "{\"language\":\"ru\"}"))
			.hasStatus(HttpStatus.NO_CONTENT);
		assertThat(person.browser().get("/api/v1/auth/me")).bodyJson().extractingPath("$.language").isEqualTo("ru");
	}

	/** Без входа языка нет, а сообщить его может только вошедший участник: у менеджера кабинета и писем о новостях нет. */
	@Test
	void languageBelongsToSignedInParticipant() {
		assertThat(world.browser().get("/api/v1/auth/me")).hasStatusOk().bodyJson().extractingPath("$.language").isNull();
		assertThat(world.browser().put("/api/v1/auth/language", "{\"language\":\"ky\"}"))
			.hasStatus(HttpStatus.UNAUTHORIZED);
		assertThat(world.chief().browser().put("/api/v1/auth/language", "{\"language\":\"ky\"}"))
			.hasStatus(HttpStatus.FORBIDDEN);
	}

	/** Та же форма, но отправленная с киргизской версии сайта. */
	private static String kyrgyz(String registerJson) {
		return registerJson.replace("\"adult\":true", "\"language\":\"ky\",\"adult\":true");
	}

}
