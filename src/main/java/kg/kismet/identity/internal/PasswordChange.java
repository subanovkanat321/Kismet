package kg.kismet.identity.internal;

import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import kg.kismet.audit.AuditLog;
import kg.kismet.shared.ApiProblem;

/** Смена своего пароля. Одна и та же для участника и для менеджера. */
@Component
class PasswordChange {

	private final UserRepository users;

	private final PasswordEncoder encoder;

	private final Sessions sessions;

	private final AuditLog audit;

	private final TransactionTemplate transactions;

	PasswordChange(UserRepository users, PasswordEncoder encoder, Sessions sessions, AuditLog audit,
			TransactionTemplate transactions) {
		this.users = users;
		this.encoder = encoder;
		this.sessions = sessions;
		this.audit = audit;
		this.transactions = transactions;
	}

	/**
	 * Нынешний пароль спрашиваем ещё раз: открытый вход мог оказаться в чужих руках. Остальные
	 * входы человека (другие устройства) закрываются; тот, с которого меняют, остаётся.
	 */
	void change(long userId, String currentPassword, String newPassword, String keepSessionId) {
		var row = users.findById(userId).orElseThrow();
		if (!PasswordPolicy.matches(encoder, currentPassword, row.passwordHash())) {
			throw ApiProblem.exception(HttpStatus.UNPROCESSABLE_CONTENT, "password.wrong");
		}
		PasswordPolicy.requireFits(newPassword);
		// Хеш считаем до транзакции: bcrypt нарочно медленный (десятки миллисекунд), и соединение
		// с базой всё это время было бы занято зря
		var hash = encoder.encode(newPassword);
		// Новый пароль, закрытие остальных входов и запись в журнале — вместе: либо всё, либо ничего.
		// Иначе пароль мог бы смениться, а чужой вход на другом устройстве — остаться открытым
		transactions.executeWithoutResult(status -> {
			users.setPassword(userId, hash, false);
			sessions.closeOthers(userId, keepSessionId);
			audit.record(userId, row.role().isStaff() ? "staff.password_changed" : "user.password_changed", "user", userId);
		});
	}

}
