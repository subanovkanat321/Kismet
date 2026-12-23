package kg.kismet.identity.internal;

import java.time.Clock;
import java.time.OffsetDateTime;

import jakarta.servlet.http.HttpServletRequest;

import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

import kg.kismet.audit.AuditLog;
import kg.kismet.identity.internal.UserRepository.UserRow;
import kg.kismet.shared.ApiProblem;
import kg.kismet.shared.CurrentUser;
import kg.kismet.shared.DataProtection;
import kg.kismet.shared.PhoneNumber;

/**
 * Проверка телефона и пароля. Намеренно без общей транзакции: неудачная попытка должна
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

	/** С ним сверяем пароль, когда номера нет: ответ занимает столько же времени, сколько настоящая проверка. */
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

	/** Что получилось: вошёл или (только менеджер) должен сначала настроить второй шаг. */
	record Result(CurrentUser user, boolean mustChangePassword, boolean totpSetupRequired) {
	}

	/**
	 * @param staff вход в панель менеджера: аккаунт участника там «не существует», и наоборот
	 * @param totpCode код второго шага; участнику не нужен
	 * @param request нужен, чтобы узнать «знакомый браузер» ({@link Devices}): у него свой счётчик ошибок
	 */
	Result login(String rawPhone, String password, String totpCode, boolean staff, HttpServletRequest request) {
		var now = OffsetDateTime.now(clock);
		var phone = PhoneNumber.parse(rawPhone).orElse(null);
		if (phone == null) {
			encoder.matches(String.valueOf(password), dummyHash);
			throw invalid();
		}
		var user = users.findByPhoneIndex(protection.index(phone.value()))
			.filter(row -> row.active() && row.role().isStaff() == staff)
			.orElse(null);
		// Для номера без аккаунта счётчик такой же, как для настоящего: по задержке не видно, есть ли номер
		var key = devices.throttleKey(request, phone, user == null ? null : user.id());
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
		var current = new CurrentUser(user.id(), user.role(), user.managesSex());
		if (staff && !user.totpConfirmed()) {
			throttle.succeeded(key);
			return new Result(current, false, true);
		}
		if (staff && !totpMatches(user, totpCode)) {
			throttle.failed(key, now);
			// Отдельный код: пароль верный, панель покажет поле для кода. Перебор кода ограничен тем же счётчиком
			throw ApiProblem.exception(HttpStatus.UNAUTHORIZED, "auth.totp_required");
		}
		throttle.succeeded(key);
		audit.record(user.id(), "user.login", "user", user.id());
		return new Result(current, user.mustChangePassword(), false);
	}

	private boolean totpMatches(UserRow user, String code) {
		var secret = protection.open(user.totpSealed(), UserRepository.totpContext(user.id()));
		return Totp.matches(secret, code, clock.instant());
	}

	/** Одна ошибка на «нет такого номера», «неверный пароль» и «заблокирован»: не подсказываем, что именно не так. */
	private static RuntimeException invalid() {
		return ApiProblem.exception(HttpStatus.UNAUTHORIZED, "auth.invalid");
	}

}
