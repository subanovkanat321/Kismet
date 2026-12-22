package kg.kismet;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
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

	@Test
	void unknownApiAddressIsClosedWithoutRedirect() {
		assertThat(mvc.get().uri("/api/v1/profiles/1")).hasStatus(401).doesNotContainHeader("Location");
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
