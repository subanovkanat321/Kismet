package kg.kismet;

import org.junit.jupiter.api.Test;
import org.springframework.modulith.core.ApplicationModules;
import org.springframework.modulith.docs.Documenter;

/**
 * Проверяет границы модулей: нет циклов между модулями и обращений
 * к внутренним подпакетам чужого модуля. Spring-контекст и база не нужны.
 */
class ModularityTests {

	private final ApplicationModules modules = ApplicationModules.of(KismetApplication.class);

	@Test
	void verifiesModuleBoundaries() {
		modules.verify();
	}

	@Test
	void writesModuleDocumentation() {
		// Диаграммы модулей в target/spring-modulith-docs
		new Documenter(modules).writeDocumentation();
	}

}
