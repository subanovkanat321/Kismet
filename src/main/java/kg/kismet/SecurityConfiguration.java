package kg.kismet;

import java.io.IOException;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.logout.HttpStatusReturningLogoutSuccessHandler;
import org.springframework.security.web.authentication.www.BasicAuthenticationFilter;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Кто куда может зайти. Принцип «запрещено всё, что не разрешено»: новый адрес закрыт,
 * пока его явно не открыли здесь. Здесь проверяется только роль; право на конкретную анкету,
 * фото или телефон проверяет модуль, которому они принадлежат.
 */
@Configuration(proxyBeanMethods = false)
@EnableMethodSecurity
class SecurityConfiguration {

	@Bean
	SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {
		http.authorizeHttpRequests(requests -> requests
				// /error: без него вместо 404 получился бы 401
				.requestMatchers("/error", "/actuator/health", "/actuator/health/liveness", "/actuator/health/readiness")
				.permitAll()
				// Без входа: регистрация, вход, «кто я», тексты согласий
				.requestMatchers(HttpMethod.POST, "/api/v1/auth/register", "/api/v1/auth/login",
						"/api/v1/auth/reset", "/api/admin/v1/auth/login")
				.permitAll()
				.requestMatchers(HttpMethod.GET, "/api/v1/auth/me", "/api/admin/v1/auth/me", "/api/v1/consents/texts")
				.permitAll()
				// Ссылка человеку, чью анкету начал родственник: входа у него ещё нет, право даёт сама ссылка
				.requestMatchers("/api/v1/claims/*", "/api/v1/claims/*/accept", "/api/v1/claims/*/decline")
				.permitAll()
				// Менеджер с паролем, но без настроенного второго шага — только его настройка
				.requestMatchers("/api/admin/v1/auth/totp", "/api/admin/v1/auth/totp/confirm")
				.hasRole("TOTP_SETUP")
				.requestMatchers("/api/admin/v1/**")
				.hasAnyRole("MANAGER", "CHIEF_MANAGER")
				.requestMatchers("/api/v1/**")
				.hasAnyRole("PARTICIPANT", "REPRESENTATIVE")
				.anyRequest()
				.denyAll())
			// Защита от CSRF (чужой сайт шлёт запрос от имени вошедшего человека): токен в cookie
			// XSRF-TOKEN, её читает наш фронт и возвращает в заголовке X-XSRF-TOKEN. Чужой сайт
			// cookie нашего домена прочитать не может, значит и заголовок не подделает
			.csrf(csrf -> csrf.spa())
			.addFilterAfter(new CsrfCookieFilter(), BasicAuthenticationFilter.class)
			.logout(logout -> logout.logoutUrl("/api/v1/auth/logout")
				.logoutSuccessHandler(new HttpStatusReturningLogoutSuccessHandler(HttpStatus.NO_CONTENT))
				.permitAll())
			// Запрос без входа на закрытый адрес не запоминаем. По умолчанию Spring Security кладёт такой запрос
			// в сессию, чтобы после входа вернуть человека на ту же страницу. У нас API: после входа никто
			// никуда не возвращается, а каждая такая сессия — строка в базе на 14 дней. Сканеры и роботы
			// плодили бы их тысячами
			.requestCache(cache -> cache.disable())
			// Приложение — API для фронта: вместо редиректа на страницу входа отвечаем кодом 401
			.exceptionHandling(errors -> errors
				.authenticationEntryPoint(
						(request, response, exception) -> problem(response, HttpStatus.UNAUTHORIZED, "auth.required"))
				.accessDeniedHandler(
						(request, response, exception) -> problem(response, HttpStatus.FORBIDDEN, "access.denied")))
			.formLogin(form -> form.disable())
			.httpBasic(basic -> basic.disable());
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

	/**
	 * Выдаёт cookie XSRF-TOKEN с первым же ответом. Без этого Spring создаёт токен лениво —
	 * когда его кто-то запросит, а для JSON-ответов никто не запрашивает, и первый POST
	 * фронта получил бы 403.
	 */
	private static final class CsrfCookieFilter extends OncePerRequestFilter {

		@Override
		protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
				throws ServletException, IOException {
			if (request.getAttribute(CsrfToken.class.getName()) instanceof CsrfToken token) {
				token.getToken();
			}
			chain.doFilter(request, response);
		}

	}

}
