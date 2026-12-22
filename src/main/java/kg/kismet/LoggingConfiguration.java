package kg.kismet;

import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.core.task.TaskDecorator;

/**
 * Номер запроса в логах: ставит {@link RequestIdFilter}, в асинхронные задачи переносит
 * {@link MdcTaskDecorator}. Формат строк — {@code logging.*} в application.yaml.
 */
@Configuration(proxyBeanMethods = false)
class LoggingConfiguration {

	/** Самым первым фильтром: номер есть уже в логах Spring Security и при ошибке 4xx/5xx. */
	@Bean
	FilterRegistrationBean<RequestIdFilter> requestIdFilter() {
		var registration = new FilterRegistrationBean<>(new RequestIdFilter());
		registration.setOrder(Ordered.HIGHEST_PRECEDENCE);
		return registration;
	}

	/**
	 * Spring Boot сам подключает единственный бин {@link TaskDecorator} к своему пулу потоков
	 * ({@code applicationTaskExecutor}), на котором работают {@code @Async} и
	 * {@code @ApplicationModuleListener}.
	 */
	@Bean
	TaskDecorator mdcTaskDecorator() {
		return new MdcTaskDecorator();
	}

}
