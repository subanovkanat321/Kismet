package kg.kismet;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpStatus;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.HttpStatusEntryPoint;

/**
 * Кто куда может зайти. Принцип «запрещено всё, что не разрешено»: новый адрес закрыт,
 * пока его явно не открыли здесь. На этапе 0 входа ещё нет, поэтому открыта только
 * проверка здоровья. Вход, роли и CSRF для фронта появятся на этапе 1 (модуль identity).
 */
@Configuration(proxyBeanMethods = false)
class SecurityConfiguration {

	@Bean
	SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {
		http.authorizeHttpRequests(requests -> requests
				// /error: без него вместо 404 получился бы 401
				.requestMatchers("/error", "/actuator/health", "/actuator/health/liveness", "/actuator/health/readiness")
				.permitAll()
				.anyRequest()
				.denyAll())
			// Приложение — API для фронта: вместо редиректа на страницу входа отвечаем кодом 401
			.exceptionHandling(errors -> errors.authenticationEntryPoint(new HttpStatusEntryPoint(HttpStatus.UNAUTHORIZED)))
			.formLogin(form -> form.disable())
			.httpBasic(basic -> basic.disable())
			.logout(logout -> logout.disable());
		return http.build();
	}

}
