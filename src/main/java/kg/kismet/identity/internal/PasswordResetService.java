package kg.kismet.identity.internal;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import kg.kismet.audit.AuditLog;
import kg.kismet.identity.PasswordResetByCode;
import kg.kismet.shared.ApiProblem;
import kg.kismet.shared.DataProtection;
import kg.kismet.shared.EmailAddress;

/**
 * Забытый пароль. Человек называет почту, на неё уходит письмо с кодом; с кодом он задаёт новый
 * пароль. Доказательство, что это хозяин аккаунта, — доступ к почтовому ящику.
 * <p>
 * По ответам нельзя узнать, зарегистрирован ли адрес: просьба о коде заканчивается одинаково для
 * адреса с аккаунтом и без, а ошибка при вводе кода одна на все случаи.
 */
@Service
class PasswordResetService {

	private final UserRepository users;

	private final EmailCodes codes;

	private final Sessions sessions;

	private final PasswordEncoder encoder;

	private final DataProtection protection;

	private final AuditLog audit;

	private final ApplicationEventPublisher events;

	private final TransactionTemplate transactions;

	PasswordResetService(UserRepository users, EmailCodes codes, Sessions sessions, PasswordEncoder encoder,
			DataProtection protection, AuditLog audit, ApplicationEventPublisher events, TransactionTemplate transactions) {
		this.transactions = transactions;
		this.events = events;
		this.users = users;
		this.codes = codes;
		this.sessions = sessions;
		this.encoder = encoder;
		this.protection = protection;
		this.audit = audit;
	}

	/**
	 * Отправить код для смены пароля. Письмо уходит, только если у адреса есть действующий аккаунт,
	 * и уходит в фоне: по времени ответа не видно, было ли оно. Правила частоты ({@link EmailCodes})
	 * действуют и для адреса без аккаунта — ответ «слишком часто» тоже ни о чём не говорит.
	 */
	void sendCode(String rawEmail, String language) {
		var email = EmailAddress.parse(rawEmail)
			.orElseThrow(() -> ApiProblem.exception(HttpStatus.UNPROCESSABLE_CONTENT, "email.invalid"));
		boolean known = users.findByEmailIndex(Emails.index(protection, email)).filter(UserRepository.UserRow::active).isPresent();
		codes.sendLater(EmailCodes.Kind.PASSWORD_RESET, email, language, known);
	}

	/**
	 * Человек вводит код из письма и новый пароль. Ошибка одна на все случаи: не подсказываем, что именно не так.
	 * <p>
	 * Адрес открыт без входа, а хеш пароля (bcrypt) считается десятую долю секунды. Поэтому хеш считаем
	 * только после верного кода и без соединения с базой: иначе несколько адресов, которые шлют сюда
	 * запросы подряд, заняли бы все соединения, и сайт встал бы для остальных.
	 *
	 * @return номер аккаунта, которому сменили пароль
	 */
	long reset(String rawEmail, String code, String newPassword) {
		PasswordPolicy.requireFits(newPassword);
		var email = EmailAddress.parse(rawEmail).orElseThrow(PasswordResetService::invalid);
		var proof = codes.check(EmailCodes.Kind.PASSWORD_RESET, email, code).orElseThrow(PasswordResetService::invalid);
		var user = users.findByEmailIndex(Emails.index(protection, email))
			.filter(UserRepository.UserRow::active)
			.orElseThrow(PasswordResetService::invalid);
		if (user.role().isStaff() && newPassword.length() < PasswordPolicy.STAFF_MIN_LENGTH) {
			// Код верный, поэтому сказать прямо можно: ответ видит только тот, у кого есть письмо
			throw ApiProblem.exception(HttpStatus.UNPROCESSABLE_CONTENT, "password.staff_too_short");
		}
		long userId = user.id();
		var passwordHash = encoder.encode(newPassword);
		boolean done = transactions.execute(tx -> {
			// Код гасится ровно один раз: из двух запросов с верным кодом строку удалит один. Если за время
			// проверки человек попросил новый код, отпечаток уже другой — и старый код не сработает
			if (!codes.spend(proof)) {
				return false;
			}
			users.setPassword(userId, passwordHash, false);
			sessions.closeAll(userId);
			audit.record(userId, user.role().isStaff() ? "staff.password_reset" : "password.reset", "user", userId);
			if (!user.role().isStaff()) {
				// Если пароль сменил не сам человек, он узнает об этом при следующем входе (или не сможет войти).
				// У менеджера кабинета с сообщениями нет: его смена пароля остаётся в журнале действий
				events.publishEvent(new PasswordResetByCode(userId));
			}
			return true;
		});
		if (!done) {
			throw invalid();
		}
		return userId;
	}

	private static RuntimeException invalid() {
		return ApiProblem.exception(HttpStatus.UNPROCESSABLE_CONTENT, "reset.invalid");
	}

}
