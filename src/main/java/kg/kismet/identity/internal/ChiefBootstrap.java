package kg.kismet.identity.internal;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

import kg.kismet.shared.PhoneNumber;
import kg.kismet.shared.Role;

/**
 * Первый главный менеджер. Создать его через панель некому, поэтому он создаётся при запуске
 * из переменных окружения — один раз, пока главного менеджера нет. Второй шаг входа он
 * настраивает сам при первом входе.
 * <p>
 * Телефон и пароль проверяются так же, как у менеджера, которого создают в панели. Если они не
 * подходят, программа не запускается и называет настройку — но не её значение: сообщение попадает
 * в журнал запуска.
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
		if (PhoneNumber.parse(phone).isEmpty()) {
			throw new IllegalStateException("KISMET_CHIEF_PHONE: это не номер телефона; пример: +996700123456");
		}
		if (password.length() < PasswordPolicy.STAFF_MIN_LENGTH || !PasswordPolicy.fits(password)) {
			throw new IllegalStateException(
					"KISMET_CHIEF_PASSWORD: пароль должен быть не короче %d знаков и не длиннее %d байт"
						.formatted(PasswordPolicy.STAFF_MIN_LENGTH, PasswordPolicy.MAX_BYTES));
		}
		long id = registration.createStaff(null, Role.CHIEF_MANAGER, phone, password, null);
		log.info("Создан главный менеджер, аккаунт {}", id);
	}

}
