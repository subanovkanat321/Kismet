package kg.kismet.identity.internal;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.Locale;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import kg.kismet.audit.AuditLog;
import kg.kismet.identity.ManagerScope;
import kg.kismet.identity.PasswordResetByCode;
import kg.kismet.shared.ApiProblem;
import kg.kismet.shared.CurrentUser;
import kg.kismet.shared.DataProtection;
import kg.kismet.shared.PhoneNumber;
import kg.kismet.shared.Role;

/**
 * Забытый пароль. SMS в сервисе пока нет, поэтому человек звонит менеджеру, менеджер
 * убеждается, что это он, и выдаёт одноразовый код на 24 часа. В базе лежит только хеш кода.
 * <p>
 * Код проходит через менеджера, значит менеджер может сам войти в чужой кабинет. Полностью это
 * закрывает только второй канал (SMS). Пока его нет: код выдаёт главный менеджер или менеджер,
 * который ведёт анкету этого человека; выдача пишется в журнал; после смены пароля человек
 * видит в кабинете сообщение, что пароль меняли по коду менеджера.
 */
@Service
class PasswordResetService {

	static final Duration VALID_FOR = Duration.ofHours(24);

	static final int MAX_ATTEMPTS = 5;

	private static final String ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";

	private static final SecureRandom RANDOM = new SecureRandom();

	private final JdbcClient jdbc;

	private final UserRepository users;

	private final Sessions sessions;

	private final PasswordEncoder encoder;

	private final DataProtection protection;

	private final AuditLog audit;

	private final Clock clock;

	private final java.util.List<ManagerScope> scopes;

	private final org.springframework.context.ApplicationEventPublisher events;

	/** С ним сверяем код, когда кода нет: ответ занимает столько же времени, сколько настоящая проверка. */
	private final String dummyHash;

	PasswordResetService(JdbcClient jdbc, UserRepository users, Sessions sessions, PasswordEncoder encoder,
			DataProtection protection, AuditLog audit, Clock clock, java.util.List<ManagerScope> scopes,
			org.springframework.context.ApplicationEventPublisher events) {
		this.scopes = scopes;
		this.events = events;
		this.jdbc = jdbc;
		this.users = users;
		this.sessions = sessions;
		this.encoder = encoder;
		this.protection = protection;
		this.audit = audit;
		this.clock = clock;
		this.dummyHash = encoder.encode("no-such-code");
	}

	record Issued(String code, OffsetDateTime expiresAt) {
	}

	/** Менеджер выдаёт код участнику. Новый код отменяет прежний. */
	@Transactional
	Issued issue(CurrentUser manager, String rawPhone) {
		var user = PhoneNumber.parse(rawPhone)
			.flatMap(phone -> users.findByPhoneIndex(protection.index(phone.value())))
			.filter(row -> row.active() && !row.role().isStaff())
			// Чужой для этого менеджера аккаунт — тот же ответ, что и «нет такого номера»
			.filter(row -> manager.role() == Role.CHIEF_MANAGER
					|| scopes.stream().anyMatch(scope -> scope.covers(manager, row.id())))
			.orElseThrow(() -> ApiProblem.exception(HttpStatus.NOT_FOUND, "user.not_found"));
		var code = new StringBuilder();
		for (int i = 0; i < 8; i++) {
			code.append(ALPHABET.charAt(RANDOM.nextInt(ALPHABET.length())));
		}
		var expires = OffsetDateTime.now(clock).plus(VALID_FOR);
		jdbc.sql("""
				insert into password_resets (user_id, code_hash, expires_at) values (:user, :hash, :expires)
				on conflict (user_id) do update set code_hash = excluded.code_hash, expires_at = excluded.expires_at, attempts = 0""")
			.param("user", user.id())
			.param("hash", encoder.encode(code.toString()))
			.param("expires", expires)
			.update();
		audit.record(manager.id(), "password.reset_issued", "user", user.id());
		return new Issued(code.toString(), expires);
	}

	/**
	 * Человек вводит код и новый пароль. Ошибка одна на все случаи: не подсказываем, что именно не так.
	 *
	 * @return номер аккаунта, которому сменили пароль
	 */
	@Transactional(noRollbackFor = org.springframework.web.ErrorResponseException.class)
	long reset(String rawPhone, String code, String newPassword) {
		PasswordPolicy.requireFits(newPassword);
		var now = OffsetDateTime.now(clock);
		var user = PhoneNumber.parse(rawPhone)
			.flatMap(phone -> users.findByPhoneIndex(protection.index(phone.value())))
			.filter(row -> row.active() && !row.role().isStaff())
			.orElse(null);
		var hash = user == null ? null
				: jdbc.sql("select code_hash from password_resets where user_id = :user and expires_at > :now and attempts < :max for update")
					.param("user", user.id())
					.param("now", now)
					.param("max", MAX_ATTEMPTS)
					.query(String.class)
					.optional()
					.orElse(null);
		boolean matches = encoder.matches(String.valueOf(code).trim().toUpperCase(Locale.ROOT), hash == null ? dummyHash : hash);
		if (hash == null || !matches) {
			if (user != null) {
				jdbc.sql("update password_resets set attempts = attempts + 1 where user_id = :user").param("user", user.id()).update();
			}
			throw ApiProblem.exception(HttpStatus.UNPROCESSABLE_CONTENT, "reset.invalid");
		}
		jdbc.sql("delete from password_resets where user_id = :user").param("user", user.id()).update();
		users.setPassword(user.id(), encoder.encode(newPassword), false);
		sessions.closeAll(user.id());
		audit.record(user.id(), "password.reset", "user", user.id());
		// Если пароль сменил не сам человек, он узнает об этом при следующем входе (или не сможет войти и позвонит)
		events.publishEvent(new PasswordResetByCode(user.id()));
		return user.id();
	}

}
