package kg.kismet.identity.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.support.TransactionTemplate;

import kg.kismet.IntegrationTest;
import kg.kismet.TestClient;
import kg.kismet.shared.DataProtection;
import kg.kismet.shared.Role;

/**
 * Первый главный менеджер создаётся при запуске из настроек сервера. В общей базе тестов главные
 * менеджеры уже есть, поэтому «новый сервер» изображается внутри транзакции, которая откатывается.
 */
@IntegrationTest
class ChiefBootstrapTests {

	private static final String PASSWORD = "first-chief-password";

	@Autowired
	UserRepository users;

	@Autowired
	RegistrationService registration;

	@Autowired
	TransactionTemplate transactions;

	@Autowired
	JdbcClient jdbc;

	@Autowired
	PasswordEncoder encoder;

	@Autowired
	DataProtection protection;

	@Test
	void firstChiefIsCreatedFromSettingsAndOnlyOnce() {
		var phone = TestClient.newPhone();
		var later = TestClient.newPhone();

		onNewServer(() -> {
			new ChiefBootstrap(users, registration, phone, PASSWORD).run(null);

			var created = users.findByPhoneIndex(protection.index(phone)).orElseThrow();
			assertThat(created.role()).isEqualTo(Role.CHIEF_MANAGER);
			assertThat(created.managesSex()).isNull();
			assertThat(encoder.matches(PASSWORD, created.passwordHash())).isTrue();
			// Второй шаг входа он настроит сам при первом входе
			assertThat(created.totpConfirmed()).isFalse();

			// Главный менеджер уже есть: следующий запуск с другими настройками никого не создаёт
			new ChiefBootstrap(users, registration, later, PASSWORD).run(null);
			assertThat(users.findByPhoneIndex(protection.index(later))).isEmpty();
		});

		assertThat(users.findByPhoneIndex(protection.index(phone))).as("транзакция теста откатилась").isEmpty();
	}

	/** Сообщение называет настройку, но не её значение: оно попадает в журнал запуска. */
	@Test
	void unusableSettingsStopStartupAndNameTheSetting() {
		var phone = TestClient.newPhone();

		onNewServer(() -> {
			assertThatThrownBy(() -> new ChiefBootstrap(users, registration, phone, "short-one").run(null))
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("KISMET_CHIEF_PASSWORD")
				.hasMessageNotContaining("short-one");
			assertThatThrownBy(() -> new ChiefBootstrap(users, registration, phone, "д".repeat(37)).run(null))
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("KISMET_CHIEF_PASSWORD");
			assertThatThrownBy(() -> new ChiefBootstrap(users, registration, "55555", PASSWORD).run(null))
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("KISMET_CHIEF_PHONE")
				.hasMessageNotContaining("55555");
			assertThat(users.chiefExists()).isFalse();

			// Настройки пустые — главного менеджера создадут позже; запуск от этого не падает
			new ChiefBootstrap(users, registration, "", "").run(null);
			new ChiefBootstrap(users, registration, phone, " ").run(null);
			assertThat(users.chiefExists()).isFalse();
		});
	}

	private void onNewServer(Runnable check) {
		transactions.executeWithoutResult(tx -> {
			jdbc.sql("update users set role = 'MANAGER', manages_sex = 'MALE' where role = 'CHIEF_MANAGER'").update();
			assertThat(users.chiefExists()).isFalse();
			try {
				check.run();
			}
			finally {
				tx.setRollbackOnly();
			}
		});
	}

}
