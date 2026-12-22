package kg.kismet;

import java.util.Map;

import org.slf4j.MDC;
import org.springframework.core.task.TaskDecorator;

/**
 * Переносит MDC (номер запроса) в поток, который выполнит задачу асинхронно. MDC живёт в
 * ThreadLocal — у каждого потока свой. Обработчик события ({@code @ApplicationModuleListener})
 * работает в потоке пула, и без переноса его строки лога потеряли бы номер запроса,
 * с которого всё началось.
 * <p>
 * Снимок берём в момент отправки задачи (в потоке запроса), ставим перед её запуском
 * и убираем после: поток пула переиспользуется для других задач.
 */
class MdcTaskDecorator implements TaskDecorator {

	@Override
	public Runnable decorate(Runnable task) {
		Map<String, String> context = MDC.getCopyOfContextMap();
		return () -> {
			Map<String, String> previous = MDC.getCopyOfContextMap();
			setContext(context);
			try {
				task.run();
			}
			finally {
				setContext(previous);
			}
		};
	}

	private static void setContext(Map<String, String> context) {
		if (context == null) {
			MDC.clear();
		}
		else {
			MDC.setContextMap(context);
		}
	}

}
