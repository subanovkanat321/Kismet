package kg.kismet.identity.internal;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.OffsetDateTime;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import kg.kismet.audit.AuditLog;
import kg.kismet.shared.ApiProblem;
import kg.kismet.shared.CurrentUser;
import kg.kismet.shared.DataProtection;
import kg.kismet.shared.PhoneNumber;

/**
 * Забытый пароль. SMS в сервисе пока нет, поэтому человек звонит менеджеру, менеджер
 * убеждается, что это он, и выдаёт одноразовый код на 24 часа. В базе лежит только хеш кода.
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

	/** С ним сверяем код, когда кода нет: ответ занимает столько же времени, сколько настоящая проверка. */
	private final String dummyHash;

	PasswordResetService(JdbcClient jdbc, UserRepository users, Sessions sessions, PasswordEncoder encoder,
			DataProtection protection, AuditLog audit, Clock clock) {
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

	/** Человек вводит код и новый пароль. Ошибка одна на все случаи: не подсказываем, что именно не так. */
	@Transactional(noRollbackFor = org.springframework.web.ErrorResponseException.class)
	void reset(String rawPhone, String code, String newPassword) {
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
		boolean matches = encoder.matches(String.valueOf(code).trim().toUpperCase(), hash == null ? dummyHash : hash);
		if (hash == null || !matches) {
			if (user != null) {
				jdbc.sql("update password_resets set attempts = attempts + 1 where user_id = :user").param("user", user.id()).update();
			}
			throw ApiProblem.exception(HttpStatus.UNPROCESSABLE_CONTENT, "reset.invalid");
		}
		jdbc.sql("delete from password_resets where user_id = :user").param("user", user.id()).update();
		users.setPassword(user.id(), encoder.encode(newPassword), false);
		users.resetFailedLogins(user.id());
		sessions.closeAll(user.id());
		audit.record(user.id(), "password.reset", "user", user.id());
	}

}
