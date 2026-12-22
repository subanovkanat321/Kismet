/**
 * Общие типы без бизнес-логики. Пустой allowedDependencies: shared не зависит ни от одного модуля.
 */
@ApplicationModule(displayName = "Общее", allowedDependencies = {})
package kg.kismet.shared;

import org.springframework.modulith.ApplicationModule;
