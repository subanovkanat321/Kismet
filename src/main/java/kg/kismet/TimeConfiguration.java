package kg.kismet;

import java.time.Clock;
import java.time.ZoneId;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Часы приложения. Код, которому нужно «сейчас», берёт время отсюда, а не из
 * {@code Instant.now()}. В сервисе много сроков (24 часа на проверку анкеты, 14 дней
 * на ответ), и тест проверяет их, переводя часы, а не дожидаясь.
 */
@Configuration(proxyBeanMethods = false)
class TimeConfiguration {

	@Bean
	Clock clock(@Value("${kismet.time-zone}") ZoneId zone) {
		return Clock.system(zone);
	}

}
