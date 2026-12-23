package kg.kismet.identity.internal;

import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;

import kg.kismet.shared.ApiProblem;

/** Смена своего пароля. Одна и та же для участника и для менеджера. */
@Component
class PasswordChange {

	private final UserRepository users;

	private final PasswordEncoder encoder;

	private final Sessions sessions;

	PasswordChange(UserRepository users, PasswordEncoder encoder, Sessions sessions) {
		this.users = users;
		this.encoder = encoder;
		this.sessions = sessions;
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
		users.setPassword(userId, encoder.encode(newPassword), false);
		sessions.closeOthers(userId, keepSessionId);
	}

}
