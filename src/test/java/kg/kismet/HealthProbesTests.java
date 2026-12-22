package kg.kismet;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

/**
 * Пробы для Docker: liveness — «процесс жив», readiness — «готов принимать
 * запросы». Состав групп в ответе обычно скрыт; здесь открыт свойствами, чтобы проверить, что
 * база входит только в readiness.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(properties = { "management.endpoint.health.group.readiness.show-components=always",
		"management.endpoint.health.group.liveness.show-components=always" })
@AutoConfigureMockMvc
class HealthProbesTests {

	@Autowired
	MockMvcTester mvc;

	@Test
	void readinessIncludesDatabase() {
		var json = assertThat(mvc.get().uri("/actuator/health/readiness")).hasStatusOk().bodyJson();

		json.extractingPath("$.status").isEqualTo("UP");
		json.extractingPath("$.components.db.status").isEqualTo("UP");
		json.extractingPath("$.components.readinessState.status").isEqualTo("UP");
	}

	/** Упала база — перезапуск приложения не поможет, поэтому liveness о базе не знает. */
	@Test
	void livenessDoesNotDependOnDatabase() {
		var json = assertThat(mvc.get().uri("/actuator/health/liveness")).hasStatusOk().bodyJson();

		json.extractingPath("$.status").isEqualTo("UP");
		json.doesNotHavePath("$.components.db");
	}

	/** Общий /actuator/health — единственный адрес Actuator, который будет виден снаружи. */
	@Test
	void plainHealthHidesComponents() {
		var json = assertThat(mvc.get().uri("/actuator/health")).hasStatusOk().bodyJson();

		json.extractingPath("$.status").isEqualTo("UP");
		json.doesNotHavePath("$.components");
	}

}
