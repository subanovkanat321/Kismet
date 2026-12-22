package kg.kismet.identity.internal;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

import kg.kismet.shared.Role;

/**
 * Первый главный менеджер. Создать его через панель некому, поэтому он создаётся при запуске
 * из переменных окружения — один раз, пока главного менеджера нет. Второй шаг входа он
 * настраивает сам при первом входе.
 */
@Component
class ChiefBootstrap implements ApplicationRunner {

	private static final Logger log = LoggerFactory.getLogger(ChiefBootstrap.class);

	private final UserRepository users;

	private final RegistrationService registration;

	private final String phone;

	private final String password;

	ChiefBootstrap(UserRepository users, RegistrationService registration, @Value("${kismet.chief.phone}") String phone,
			@Value("${kismet.chief.password}") String password) {
		this.users = users;
		this.registration = registration;
		this.phone = phone;
		this.password = password;
	}

	@Override
	public void run(ApplicationArguments args) {
		if (phone.isBlank() || password.isBlank() || users.chiefExists()) {
			return;
		}
		long id = registration.createStaff(null, Role.CHIEF_MANAGER, phone, password, null);
		log.info("Создан главный менеджер, аккаунт {}", id);
	}

}
