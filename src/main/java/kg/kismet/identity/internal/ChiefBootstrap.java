package kg.kismet.identity.internal;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

import kg.kismet.shared.EmailAddress;
import kg.kismet.shared.Role;

/**
 * Первый главный менеджер. Создать его через панель некому, поэтому он создаётся при запуске
 * из переменных окружения — один раз, пока главного менеджера нет.
 * <p>
 * Почта и пароль проверяются так же, как у менеджера, которого создают в панели. Если они не
 * подходят, программа не запускается и называет настройку — но не её значение: сообщение попадает
 * в журнал запуска.
 * <p>
 * Особый случай — база, где главный менеджер создан ещё до входа по почте: почты у него нет, и
 * войти он не может. Тогда запуск не создаёт второго главного, а задаёт прежнему почту и пароль
 * из окружения.
 */
@Component
class ChiefBootstrap implements ApplicationRunner {

	private static final Logger log = LoggerFactory.getLogger(ChiefBootstrap.class);

	private final UserRepository users;

	private final RegistrationService registration;

	private final String email;

	private final String password;

	ChiefBootstrap(UserRepository users, RegistrationService registration, @Value("${kismet.chief.email}") String email,
			@Value("${kismet.chief.password}") String password) {
		this.users = users;
		this.registration = registration;
		this.email = email;
		this.password = password;
	}

	@Override
	public void run(ApplicationArguments args) {
		if (email.isBlank() || password.isBlank()) {
			return;
		}
		var chiefs = users.findChiefs();
		if (!chiefs.isEmpty() && chiefs.getFirst().emailSealed() != null) {
			// Главный менеджер, который может войти, уже есть
			return;
		}
		var address = EmailAddress.parse(email)
			.orElseThrow(() -> new IllegalStateException("KISMET_CHIEF_EMAIL: это не адрес почты; пример: owner@example.kg"));
		if (password.length() < PasswordPolicy.STAFF_MIN_LENGTH || !PasswordPolicy.fits(password)) {
			throw new IllegalStateException(
					"KISMET_CHIEF_PASSWORD: пароль должен быть не короче %d знаков и не длиннее %d байт"
						.formatted(PasswordPolicy.STAFF_MIN_LENGTH, PasswordPolicy.MAX_BYTES));
		}
		if (chiefs.isEmpty()) {
			long id = registration.createStaff(null, Role.CHIEF_MANAGER, address.value(), password, null);
			log.info("Создан главный менеджер, аккаунт {}", id);
		}
		else {
			long id = chiefs.getFirst().id();
			if (!registration.giveStaffEmail(id, address, password)) {
				throw new IllegalStateException("KISMET_CHIEF_EMAIL: эта почта уже занята другим аккаунтом");
			}
			log.info("Главному менеджеру (аккаунт {}) заданы почта и пароль для входа", id);
		}
	}

}
