package kg.kismet.identity.internal;

import java.time.Clock;
import java.time.OffsetDateTime;

import jakarta.servlet.http.HttpServletRequest;

import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

import kg.kismet.audit.AuditLog;
import kg.kismet.shared.ApiProblem;
import kg.kismet.shared.CurrentUser;
import kg.kismet.shared.DataProtection;
import kg.kismet.shared.EmailAddress;

/**
 * Проверка почты и пароля. Намеренно без общей транзакции: неудачная попытка должна
 * записаться в счётчик, даже когда метод заканчивается исключением.
 */
@Service
class LoginService {

	private final UserRepository users;

	private final PasswordEncoder encoder;

	private final DataProtection protection;

	private final Clock clock;

	private final AuditLog audit;

	private final LoginThrottle throttle;

	private final Devices devices;

	/** С ним сверяем пароль, когда адреса нет: ответ занимает столько же времени, сколько настоящая проверка. */
	private final String dummyHash;

	LoginService(UserRepository users, PasswordEncoder encoder, DataProtection protection, Clock clock, AuditLog audit,
			LoginThrottle throttle, Devices devices) {
		this.throttle = throttle;
		this.devices = devices;
		this.users = users;
		this.encoder = encoder;
		this.protection = protection;
		this.clock = clock;
		this.audit = audit;
		this.dummyHash = encoder.encode("no-such-user");
	}

	record Result(CurrentUser user, boolean mustChangePassword) {
	}

	/**
	 * @param staff вход в панель менеджера: аккаунт участника там «не существует», и наоборот
	 * @param request нужен, чтобы узнать «знакомый браузер» ({@link Devices}): у него свой счётчик ошибок
	 */
	Result login(String rawEmail, String password, boolean staff, HttpServletRequest request) {
		var now = OffsetDateTime.now(clock);
		var email = EmailAddress.parse(rawEmail).orElse(null);
		if (email == null) {
			// То, что почтой не является, аккаунтом быть не может — и тот, кто это прислал, знает сам.
			// Пароль с «пустышкой» здесь не сверяем: скрывать нечего, а процессор тратился бы зря
			throw invalid();
		}
		var user = users.findByEmailIndex(Emails.index(protection, email))
			.filter(row -> row.active() && row.role().isStaff() == staff)
			.orElse(null);
		// Для адреса без аккаунта счётчик такой же, как для настоящего: по задержке не видно, есть ли такой адрес
		var key = devices.throttleKey(request, email, user == null ? null : user.id());
		var wait = throttle.lockedFor(key, now);
		if (wait.isPresent()) {
			var problem = ApiProblem.of(HttpStatus.TOO_MANY_REQUESTS, "auth.too_many_attempts");
			problem.setProperty("retryAfterSeconds", wait.get().toSeconds() + 1);
			throw new org.springframework.web.ErrorResponseException(HttpStatus.TOO_MANY_REQUESTS, problem, null);
		}
		if (user == null) {
			encoder.matches(String.valueOf(password), dummyHash);
			throttle.failed(key, now);
			throw invalid();
		}
		if (!PasswordPolicy.matches(encoder, password, user.passwordHash())) {
			throttle.failed(key, now);
			throw invalid();
		}
		throttle.succeeded(key);
		audit.record(user.id(), "user.login", "user", user.id());
		return new Result(new CurrentUser(user.id(), user.role(), user.managesSex()), user.mustChangePassword());
	}

	/** Одна ошибка на «нет такого адреса», «неверный пароль» и «заблокирован»: не подсказываем, что именно не так. */
	private static RuntimeException invalid() {
		return ApiProblem.exception(HttpStatus.UNAUTHORIZED, "auth.invalid");
	}

}
