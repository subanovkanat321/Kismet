/**
 * Отправка писем. Модуль ничего не знает о том, что в письме: текст готовит тот, кто отправляет.
 */
@ApplicationModule(displayName = "Почта", allowedDependencies = "shared")
package kg.kismet.mail;

import org.springframework.modulith.ApplicationModule;
