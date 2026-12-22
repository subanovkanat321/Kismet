package kg.kismet;

import java.io.IOException;

import jakarta.servlet.http.HttpServletResponse;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpStatus;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.web.SecurityFilterChain;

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
			.exceptionHandling(errors -> errors
				.authenticationEntryPoint(
						(request, response, exception) -> problem(response, HttpStatus.UNAUTHORIZED, "auth.required"))
				.accessDeniedHandler(
						(request, response, exception) -> problem(response, HttpStatus.FORBIDDEN, "access.denied")))
			.formLogin(form -> form.disable())
			.httpBasic(basic -> basic.disable())
			.logout(logout -> logout.disable());
		return http.build();
	}

	/**
	 * Ошибка в том же формате, что у контроллеров ({@code ApiErrors}): Problem Details с полем
	 * {@code code}. Фильтры безопасности срабатывают до контроллеров, поэтому тело пишем сами.
	 * Код — наши константы без кавычек, экранировать нечего.
	 */
	private static void problem(HttpServletResponse response, HttpStatus status, String code) throws IOException {
		response.setStatus(status.value());
		response.setContentType("application/problem+json;charset=UTF-8");
		response.getWriter()
			.write("{\"status\":%d,\"title\":\"%s\",\"code\":\"%s\"}".formatted(status.value(),
					status.getReasonPhrase(), code));
	}

}
