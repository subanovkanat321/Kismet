package kg.kismet;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class RequestIdFilterTests {

	private final RequestIdFilter filter = new RequestIdFilter();

	@Test
	void keepsIdFromNginx() throws Exception {
		var request = new MockHttpServletRequest();
		request.addHeader(RequestIdFilter.HEADER, "4f1c2b9e8d7a6f5e4d3c2b1a0f9e8d7c");
		var seen = new AtomicReference<String>();
		var response = new MockHttpServletResponse();

		filter.doFilter(request, response, (req, res) -> seen.set(MDC.get(RequestIdFilter.MDC_KEY)));

		assertThat(seen).hasValue("4f1c2b9e8d7a6f5e4d3c2b1a0f9e8d7c");
		assertThat(response.getHeader(RequestIdFilter.HEADER)).isEqualTo("4f1c2b9e8d7a6f5e4d3c2b1a0f9e8d7c");
		// Поток вернулся в пул Tomcat чистым
		assertThat(MDC.get(RequestIdFilter.MDC_KEY)).isNull();
	}

	@Test
	void createsIdWhenHeaderMissing() throws Exception {
		var response = new MockHttpServletResponse();

		filter.doFilter(new MockHttpServletRequest(), response, new MockFilterChain());

		assertThat(response.getHeader(RequestIdFilter.HEADER)).matches("[0-9a-f-]{36}");
		assertThat(MDC.get(RequestIdFilter.MDC_KEY)).isNull();
	}

	/** Перевод строки в заголовке подделал бы запись лога — такой номер заменяем своим. */
	@Test
	void replacesUnsafeHeader() {
		assertThat(RequestIdFilter.requestId("abcdefgh\n2026-10-15 ERROR fake")).isNotEqualTo(
				"abcdefgh\n2026-10-15 ERROR fake").matches("[0-9a-f-]{36}");
		assertThat(RequestIdFilter.requestId("short")).matches("[0-9a-f-]{36}");
		assertThat(RequestIdFilter.requestId("x".repeat(65))).matches("[0-9a-f-]{36}");
	}

	@Test
	void clearsMdcEvenWhenRequestFails() {
		var request = new MockHttpServletRequest();
		try {
			filter.doFilter(request, new MockHttpServletResponse(), (req, res) -> {
				throw new IllegalStateException("boom");
			});
		}
		catch (Exception expected) {
			// ошибка запроса уходит дальше — в обработчик ошибок
		}

		assertThat(MDC.get(RequestIdFilter.MDC_KEY)).isNull();
	}

}
