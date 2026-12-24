package kg.kismet;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.time.Duration;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * События между модулями сначала записываются в таблицу event_publication (чтобы не потеряться при
 * перезапуске), потом обрабатываются. Запись об обработанном событии должна стираться: иначе таблица
 * только растёт — по строке на каждое одобрение анкеты, каждое изменение анкеты и ответа.
 */
@IntegrationTest
class EventPublicationTests {

	@Autowired
	TestWorld world;

	@Autowired
	JdbcClient jdbc;

	@Test
	void handledEventLeavesNoRowBehind() {
		// Одобрение анкет публикует события; пара готова, когда подбор их обработал
		world.couple();

		// Полсекунды подряд обработанных записей нет: без настройки они появились бы сразу и остались
		await().during(Duration.ofMillis(500))
			.atMost(Duration.ofSeconds(10))
			.untilAsserted(() -> assertThat(
					jdbc.sql("select count(*) from event_publication where completion_date is not null").query(Long.class).single())
				.isZero());
	}

}
