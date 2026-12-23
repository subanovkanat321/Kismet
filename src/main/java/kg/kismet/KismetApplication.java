package kg.kismet;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.boot.security.autoconfigure.UserDetailsServiceAutoConfiguration;

/**
 * Вход устроен свой (модуль identity). Готовый «пользователь по умолчанию» из Spring Boot не нужен:
 * он создаёт в памяти аккаунт {@code user} и печатает его пароль в журнал при каждом старте.
 */
@SpringBootApplication(exclude = UserDetailsServiceAutoConfiguration.class)
@ConfigurationPropertiesScan
public class KismetApplication {

	public static void main(String[] args) {
		SpringApplication.run(KismetApplication.class, args);
	}

}
