package kg.kismet;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;

class MdcTaskDecoratorTests {

	private final MdcTaskDecorator decorator = new MdcTaskDecorator();

	@AfterEach
	void clear() {
		MDC.clear();
	}

	@Test
	void carriesRequestIdToAnotherThreadAndCleansUp() throws Exception {
		var seen = new AtomicReference<String>();
		var afterTask = new AtomicReference<String>("not checked");
		try (var pool = Executors.newSingleThreadExecutor()) {
			MDC.put("requestId", "request-1");
			var task = decorator.decorate(() -> seen.set(MDC.get("requestId")));
			MDC.clear();

			pool.submit(task).get();
			// Тот же поток пула берёт следующую задачу: чужого номера у него быть не должно
			pool.submit(() -> afterTask.set(MDC.get("requestId"))).get();
		}

		assertThat(seen).hasValue("request-1");
		assertThat(afterTask.get()).isNull();
	}

	@Test
	void withoutContextTaskRunsWithEmptyMdc() throws Exception {
		var seen = new AtomicReference<String>("not checked");
		try (var pool = Executors.newSingleThreadExecutor()) {
			pool.submit(() -> MDC.put("requestId", "stale")).get();

			pool.submit(decorator.decorate(() -> seen.set(MDC.get("requestId")))).get();
		}

		assertThat(seen.get()).isNull();
	}

}
