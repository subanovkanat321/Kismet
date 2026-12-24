package kg.kismet;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

import jakarta.servlet.http.Cookie;

import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/**
 * «Браузер» для тестов: помнит cookie между запросами (сессия входа, токен CSRF) и сам
 * подставляет заголовок X-XSRF-TOKEN, как это делает фронт. У каждого человека в тесте — свой.
 */
public class TestClient {

	private static final AtomicLong PHONES = new AtomicLong(700_100_000L);

	private static final AtomicLong EMAILS = new AtomicLong();

	private final MockMvcTester mvc;

	// Потокобезопасная: в тестах на одновременные запросы один «браузер» работает из нескольких потоков
	private final Map<String, Cookie> cookies = new ConcurrentHashMap<>();

	public TestClient(MockMvcTester mvc) {
		this.mvc = mvc;
	}

	/** Новый номер телефона, которого в базе ещё нет. */
	public static String newPhone() {
		return "+996" + PHONES.incrementAndGet();
	}

	/** Новый адрес почты, которого в базе ещё нет. */
	public static String newEmail() {
		return "person" + EMAILS.incrementAndGet() + "@kismet.test";
	}

	public MvcTestResult get(String uri, Object... vars) {
		return send(HttpMethod.GET, null, uri, vars);
	}

	public MvcTestResult post(String uri, String json, Object... vars) {
		return send(HttpMethod.POST, json, uri, vars);
	}

	public MvcTestResult put(String uri, String json, Object... vars) {
		return send(HttpMethod.PUT, json, uri, vars);
	}

	public MvcTestResult delete(String uri, Object... vars) {
		return send(HttpMethod.DELETE, null, uri, vars);
	}

	/** Загрузка файла, как из формы в браузере. */
	public MvcTestResult upload(String uri, byte[] file) {
		if (!cookies.containsKey("XSRF-TOKEN")) {
			get("/api/v1/auth/me");
		}
		var request = mvc.post().uri(uri).multipart().file(new MockMultipartFile("file", "photo.jpg", "image/jpeg", file));
		request.cookie(cookies.values().toArray(Cookie[]::new));
		request.header("X-XSRF-TOKEN", cookies.get("XSRF-TOKEN").getValue());
		return request.exchange();
	}

	private MvcTestResult send(HttpMethod method, String json, String uri, Object... vars) {
		if (method != HttpMethod.GET && !cookies.containsKey("XSRF-TOKEN")) {
			get("/api/v1/auth/me");
		}
		var request = mvc.method(method).uri(uri, vars);
		if (!cookies.isEmpty()) {
			request.cookie(cookies.values().toArray(Cookie[]::new));
		}
		if (cookies.containsKey("XSRF-TOKEN")) {
			request.header("X-XSRF-TOKEN", cookies.get("XSRF-TOKEN").getValue());
		}
		if (json != null) {
			request.contentType(MediaType.APPLICATION_JSON).content(json);
		}
		var result = request.exchange();
		for (var cookie : result.getResponse().getCookies()) {
			if (cookie.getMaxAge() == 0) {
				cookies.remove(cookie.getName());
			}
			else {
				cookies.put(cookie.getName(), new Cookie(cookie.getName(), cookie.getValue()));
			}
		}
		return result;
	}

}
