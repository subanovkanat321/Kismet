package kg.kismet;

import java.io.IOException;
import java.util.UUID;
import java.util.regex.Pattern;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.slf4j.MDC;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Номер запроса в каждой строке лога. Без него строки разных запросов перемешаны: по жалобе
 * «анкета не сохранилась» не понять, какие ошибки относятся к этому человеку. Номер случайный
 * и ничего не говорит о человеке — в отличие от телефона или имени, которых в логах быть не должно.
 * <p>
 * Номер берём из заголовка {@code X-Request-Id}, который ставит nginx ({@code $request_id}),
 * иначе создаём сами (запрос мимо nginx, тесты). Кладём в MDC — «карман» логгера, привязанный
 * к текущему потоку: logback сам дописывает его в каждую строку, отданную из этого потока.
 * Возвращаем тем же заголовком, чтобы номер можно было найти и со стороны клиента.
 */
class RequestIdFilter extends OncePerRequestFilter {

	static final String HEADER = "X-Request-Id";

	static final String MDC_KEY = "requestId";

	/**
	 * Чужой заголовок попадает прямо в лог. Без проверки клиент прислал бы перевод строки и
	 * подделал целую запись лога (log injection) или раздул бы лог мегабайтной строкой.
	 */
	private static final Pattern SAFE = Pattern.compile("[A-Za-z0-9-]{8,64}");

	@Override
	protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
			throws ServletException, IOException {
		var requestId = requestId(request.getHeader(HEADER));
		MDC.put(MDC_KEY, requestId);
		response.setHeader(HEADER, requestId);
		try {
			chain.doFilter(request, response);
		}
		finally {
			// Потоки Tomcat переиспользуются: не убрать — следующий запрос в этом потоке
			// получил бы в логах чужой номер
			MDC.remove(MDC_KEY);
		}
	}

	static String requestId(String header) {
		return header != null && SAFE.matcher(header).matches() ? header : UUID.randomUUID().toString();
	}

}
