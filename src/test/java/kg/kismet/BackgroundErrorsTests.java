package kg.kismet;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

/**
 * Фоновая работа упала — в лог идёт класс ошибки и место в коде, но не её текст: в тексте ошибки
 * базы бывают личные данные. Проверяем настоящие пулы приложения, а не обработчики по отдельности:
 * важно, что обработчики к ним подключены.
 */
@IntegrationTest
@ExtendWith(OutputCaptureExtension.class)
class BackgroundErrorsTests {

	@Autowired
	FailingBackgroundWork work;

	@Autowired
	ThreadPoolTaskScheduler scheduler;

	@Test
	void failedEventHandlerIsLoggedWithoutExceptionText(CapturedOutput output) {
		work.failInBackground();

		await().atMost(Duration.ofSeconds(10))
			.untilAsserted(() -> assertThat(output.getAll())
				.contains("Ошибка в фоновом обработчике FailingBackgroundWork.failInBackground: java.lang.IllegalStateException"));
		assertThat(output.getAll()).doesNotContain(FailingBackgroundWork.SECRET);
	}

	@Test
	void failedScheduledTaskIsLoggedWithoutExceptionText(CapturedOutput output) {
		scheduler.schedule(() -> {
			throw new IllegalStateException(FailingBackgroundWork.SECRET);
		}, Instant.now());

		await().atMost(Duration.ofSeconds(10))
			.untilAsserted(() -> assertThat(output.getAll())
				.contains("Ошибка в задаче по расписанию: java.lang.IllegalStateException"));
		assertThat(output.getAll()).doesNotContain(FailingBackgroundWork.SECRET);
	}

	/**
	 * Долгая задача (ночной пересчёт подбора) не задерживает остальные: интересы истекают, а
	 * просроченные ссылки стираются по расписанию и во время пересчёта. С одним потоком, как по
	 * умолчанию, вторая задача ждала бы конца первой.
	 */
	@Test
	void longScheduledTaskDoesNotHoldBackOthers() throws Exception {
		var started = new CountDownLatch(1);
		var release = new CountDownLatch(1);
		var otherRan = new CountDownLatch(1);
		scheduler.schedule(() -> {
			started.countDown();
			try {
				release.await(30, TimeUnit.SECONDS);
			}
			catch (InterruptedException e) {
				Thread.currentThread().interrupt();
			}
		}, Instant.now());
		try {
			assertThat(started.await(10, TimeUnit.SECONDS)).isTrue();

			scheduler.schedule(otherRan::countDown, Instant.now());

			assertThat(otherRan.await(10, TimeUnit.SECONDS)).isTrue();
		}
		finally {
			release.countDown();
		}
	}

}
