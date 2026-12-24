package kg.kismet.notify.internal;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;

import kg.kismet.IntegrationTest;
import kg.kismet.TestWorld;
import kg.kismet.shared.Sex;

@IntegrationTest
class NotifyTests {

	@Autowired
	TestWorld world;

	/**
	 * Значок в меню спрашивает одно число, а не весь список. Число то же, что в списке,
	 * считается только по своим сообщениям и обнуляется, когда человек открыл «Сообщения».
	 */
	@Test
	void unreadCountMatchesInboxAndIsPerPerson() {
		var person = world.approved(Sex.FEMALE, 3);
		var other = world.approved(Sex.FEMALE, 3);

		var inbox = person.browser().get("/api/v1/notifications");
		assertThat(TestWorld.body(inbox)).contains("profile.approved");
		assertThat(inbox).bodyJson().extractingPath("$.unread").isEqualTo(1);
		var unread = person.browser().get("/api/v1/notifications/unread");
		assertThat(unread).hasStatusOk().bodyJson().extractingPath("$.unread").isEqualTo(1);
		// В коротком ответе только число: ни кодов сообщений, ни дат
		assertThat(TestWorld.body(unread)).isEqualTo("{\"unread\":1}");

		assertThat(person.browser().post("/api/v1/notifications/read", null)).hasStatus(HttpStatus.NO_CONTENT);

		assertThat(person.browser().get("/api/v1/notifications/unread")).bodyJson().extractingPath("$.unread").isEqualTo(0);
		assertThat(other.browser().get("/api/v1/notifications/unread")).bodyJson().extractingPath("$.unread").isEqualTo(1);
		assertThat(world.browser().get("/api/v1/notifications/unread")).hasStatus(HttpStatus.UNAUTHORIZED);
	}

}
