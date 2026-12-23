package kg.kismet;

import org.springframework.scheduling.annotation.Async;

/**
 * Фоновая работа, которая всегда падает. Нужна одному тесту ({@link BackgroundErrorsTests}):
 * по ней видно, что приложение пишет в лог, когда обработчик события упал.
 */
public class FailingBackgroundWork {

	/** Текст ошибки с «личными данными»: в логе его быть не должно. */
	static final String SECRET = "Key (phone)=(+996700123456) already exists";

	@Async
	public void failInBackground() {
		throw new IllegalStateException(SECRET);
	}

}
