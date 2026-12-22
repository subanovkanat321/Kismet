package kg.kismet;

import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * Асинхронные обработчики событий между модулями ({@code @ApplicationModuleListener}) и задачи
 * по расписанию. Сроки (14 дней на ссылку, 24 часа на проверку) хранятся в базе самим состоянием:
 * задача раз в минуту ищет просроченное. Перезапуск ничего не теряет.
 */
@Configuration(proxyBeanMethods = false)
@EnableAsync
@EnableScheduling
class AsyncConfiguration {
}
