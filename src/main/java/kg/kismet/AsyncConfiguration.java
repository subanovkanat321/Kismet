package kg.kismet;

import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableAsync;

/** Асинхронные обработчики событий между модулями ({@code @ApplicationModuleListener}). */
@Configuration(proxyBeanMethods = false)
@EnableAsync
class AsyncConfiguration {
}
