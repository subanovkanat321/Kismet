package kg.kismet.identity.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.support.TransactionTemplate;

import kg.kismet.IntegrationTest;
import kg.kismet.TestClient;
import kg.kismet.TestWorld;
import kg.kismet.shared.DataProtection;
import kg.kismet.shared.EmailAddress;
import kg.kismet.shared.Role;

/**
 * Первый главный менеджер создаётся при запуске из настроек сервера. В общей базе тестов главные
 * менеджеры уже есть, поэтому «новый сервер» изображается внутри транзакции, которая откатывается.
 */
@IntegrationTest
class ChiefBootstrapTests {

	private static final String PASSWORD = "first-chief-password";

	@Autowired
	TestWorld world;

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

	@Autowired
	Clock clock;

	@Test
	void firstChiefIsCreatedFromSettingsAndOnlyOnce() {
		var email = TestClient.newEmail();
		var later = TestClient.newEmail();

		onNewServer(() -> {
			new ChiefBootstrap(users, registration, email, PASSWORD).run(null);

			var created = user(email).orElseThrow();
			assertThat(created.role()).isEqualTo(Role.CHIEF_MANAGER);
			assertThat(created.managesSex()).isNull();
			assertThat(created.phoneSealed()).as("телефон менеджеру не нужен").isNull();
			assertThat(encoder.matches(PASSWORD, created.passwordHash())).isTrue();

			// Главный менеджер уже есть: следующий запуск с другими настройками никого не создаёт и ничего не меняет
			new ChiefBootstrap(users, registration, later, "another-chief-password").run(null);
			assertThat(user(later)).isEmpty();
			assertThat(encoder.matches(PASSWORD, user(email).orElseThrow().passwordHash())).isTrue();
		});

		assertThat(user(email)).as("транзакция теста откатилась").isEmpty();
	}

	/** Сообщение называет настройку, но не её значение: оно попадает в журнал запуска. */
	@Test
	void unusableSettingsStopStartupAndNameTheSetting() {
		var email = TestClient.newEmail();

		onNewServer(() -> {
			assertThatThrownBy(() -> new ChiefBootstrap(users, registration, email, "short-one").run(null))
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("KISMET_CHIEF_PASSWORD")
				.hasMessageNotContaining("short-one");
			assertThatThrownBy(() -> new ChiefBootstrap(users, registration, email, "д".repeat(37)).run(null))
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("KISMET_CHIEF_PASSWORD");
			assertThatThrownBy(() -> new ChiefBootstrap(users, registration, "owner-at-mail.kg", PASSWORD).run(null))
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("KISMET_CHIEF_EMAIL")
				.hasMessageNotContaining("owner-at-mail.kg");
			assertThat(users.findChiefs()).isEmpty();

			// Настройки пустые — главного менеджера создадут позже; запуск от этого не падает
			new ChiefBootstrap(users, registration, "", "").run(null);
			new ChiefBootstrap(users, registration, email, " ").run(null);
			assertThat(users.findChiefs()).isEmpty();
		});
	}

	/**
	 * База, где главный менеджер создан до входа по почте: почты у него нет, войти он не может.
	 * Запуск не создаёт второго главного, а задаёт прежнему почту и пароль из настроек.
	 */
	@Test
	void chiefFromBeforeEmailLoginGetsEmailAndPassword() {
		var email = TestClient.newEmail();
		var taken = world.participant().email();

		onNewServer(() -> {
			long old = users.insert(Role.CHIEF_MANAGER, null, null, null, null, "hash-from-old-times", null,
					OffsetDateTime.now(clock));

			// Почта уже у другого аккаунта: запуск останавливается, прежний главный не тронут
			assertThatThrownBy(() -> new ChiefBootstrap(users, registration, taken, PASSWORD).run(null))
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("KISMET_CHIEF_EMAIL")
				.hasMessageNotContaining(taken);
			assertThat(users.findById(old).orElseThrow().emailSealed()).isNull();

			new ChiefBootstrap(users, registration, email, PASSWORD).run(null);

			assertThat(users.findChiefs()).hasSize(1);
			var chief = user(email).orElseThrow();
			assertThat(chief.id()).isEqualTo(old);
			assertThat(encoder.matches(PASSWORD, chief.passwordHash())).isTrue();
		});
	}

	private Optional<UserRepository.UserRow> user(String email) {
		return users.findByEmailIndex(Emails.index(protection, EmailAddress.parse(email).orElseThrow()));
	}

	private void onNewServer(Runnable check) {
		transactions.executeWithoutResult(tx -> {
			jdbc.sql("update users set role = 'MANAGER', manages_sex = 'MALE' where role = 'CHIEF_MANAGER'").update();
			assertThat(users.findChiefs()).isEmpty();
			try {
				check.run();
			}
			finally {
				tx.setRollbackOnly();
			}
		});
	}

}
