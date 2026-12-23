package kg.kismet;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

/**
 * «Запрещено всё, что не разрешено»: любой адрес, который не открыли явно, закрыт.
 * Забытый открытым адрес с личными данными — самая дорогая ошибка в этом проекте.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@AutoConfigureMockMvc
class SecurityTests {

	@Autowired
	MockMvcTester mvc;

	@Autowired
	JdbcClient jdbc;

	@Test
	void unknownApiAddressIsClosedWithoutRedirect() {
		var response = assertThat(mvc.get().uri("/api/v1/profiles/1").header("X-Request-Id", "4f1c2b9e8d7a6f5e4d3c2b1a0f9e8d7c"));

		response.hasStatus(401).doesNotContainHeader("Location")
			// Номер запроса ставится раньше Spring Security: он есть и у отказа
			.hasHeader("X-Request-Id", "4f1c2b9e8d7a6f5e4d3c2b1a0f9e8d7c");
		response.bodyJson().extractingPath("$.code").isEqualTo("auth.required");
	}

	/**
	 * Запрос без входа не заводит сессию. Иначе каждый сканер, робот и просто адрес, вставленный
	 * в строку браузера, оставлял бы в базе строку на 14 дней. Заголовок Accept здесь как у браузера
	 * или curl: именно такие запросы Spring Security по умолчанию запоминает в сессии.
	 */
	@Test
	void anonymousRequestToClosedAddressCreatesNoSession() {
		long before = jdbc.sql("select count(*) from spring_session").query(Long.class).single();

		for (var accept : new String[] { "*/*", "text/html" }) {
			assertThat(mvc.get().uri("/api/v1/profiles/1").header("Accept", accept)).hasStatus(401)
				.cookies()
				.doesNotContainCookie("SESSION");
		}

		assertThat(jdbc.sql("select count(*) from spring_session").query(Long.class).single()).isEqualTo(before);
	}

	@Test
	void otherActuatorEndpointsAreClosed() {
		assertThat(mvc.get().uri("/actuator/env")).hasStatus(401);
	}

	@Test
	void healthIsOpen() {
		assertThat(mvc.get().uri("/actuator/health")).hasStatusOk();
	}

}
