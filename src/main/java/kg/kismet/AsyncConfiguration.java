package kg.kismet;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.aop.interceptor.AsyncUncaughtExceptionHandler;
import org.springframework.boot.task.ThreadPoolTaskSchedulerCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.AsyncConfigurer;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.scheduling.annotation.EnableScheduling;

import kg.kismet.shared.Failures;

/**
 * Асинхронные обработчики событий между модулями ({@code @ApplicationModuleListener}) и задачи
 * по расписанию. Сроки (14 дней на ссылку, 24 часа на проверку) хранятся в базе самим состоянием:
 * задача раз в минуту ищет просроченное. Перезапуск ничего не теряет.
 * <p>
 * Здесь же — что писать в лог, когда фоновая работа упала. У неё нет запроса, которому можно
 * ответить ошибкой, поэтому лог — единственный след. Spring по умолчанию пишет исключение целиком,
 * с текстом, а в тексте ошибки базы бывают личные данные. Оба обработчика ниже пишут только
 * класс ошибки и место в коде ({@link Failures#describe}) — так же, как {@link ApiErrors} для запросов.
 */
@Configuration(proxyBeanMethods = false)
@EnableAsync
@EnableScheduling
class AsyncConfiguration {

	private static final Logger log = LoggerFactory.getLogger(AsyncConfiguration.class);

	/**
	 * Ошибка в асинхронном обработчике события. Пул потоков здесь не задаём (метод
	 * {@code getAsyncExecutor} не переопределён): Spring Boot подставляет свой, с переносом номера запроса.
	 * <p>
	 * Это отдельный бин, а не «класс настроек реализует {@code AsyncConfigurer}», как в старых примерах:
	 * Spring Boot оборачивает такой бин в свой объект, и класс настроек, оказавшись внутри обёртки,
	 * не смог бы создать остальные свои бины — приложение не стартует.
	 */
	@Bean
	AsyncConfigurer backgroundHandlerErrors() {
		return new AsyncConfigurer() {
			@Override
			public AsyncUncaughtExceptionHandler getAsyncUncaughtExceptionHandler() {
				return (ex, method, params) -> log.error("Ошибка в фоновом обработчике {}.{}: {}",
						method.getDeclaringClass().getSimpleName(), method.getName(), Failures.describe(ex));
			}
		};
	}

	/** Ошибка в задаче по расписанию. Задача не снимается: в следующий раз запустится как обычно. */
	@Bean
	ThreadPoolTaskSchedulerCustomizer scheduledTaskErrors() {
		return scheduler -> scheduler
			.setErrorHandler(ex -> log.error("Ошибка в задаче по расписанию: {}", Failures.describe(ex)));
	}

}
