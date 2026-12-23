package kg.kismet.identity.internal;

import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.Collection;
import java.util.Locale;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import kg.kismet.audit.AuditLog;
import kg.kismet.consent.Consents;
import kg.kismet.consent.Purpose;
import kg.kismet.identity.UserRegistered;
import kg.kismet.shared.ApiProblem;
import kg.kismet.shared.CurrentUser;
import kg.kismet.shared.DataProtection;
import kg.kismet.shared.PhoneNumber;
import kg.kismet.shared.Role;
import kg.kismet.shared.Sex;

@Service
public class RegistrationService {

	private final UserRepository users;

	private final InviteRepository invites;

	private final PasswordEncoder encoder;

	private final DataProtection protection;

	private final Consents consents;

	private final AuditLog audit;

	private final ApplicationEventPublisher events;

	private final Clock clock;

	private final TransactionTemplate transactions;

	/** Номер уже зарегистрирован. Своё исключение, чтобы отличить этот отказ от остальных. */
	private static final class PhoneTaken extends RuntimeException {

		private static final long serialVersionUID = 1L;

	}

	RegistrationService(UserRepository users, InviteRepository invites, PasswordEncoder encoder,
			DataProtection protection, Consents consents, AuditLog audit, ApplicationEventPublisher events, Clock clock,
			TransactionTemplate transactions) {
		this.transactions = transactions;
		this.users = users;
		this.invites = invites;
		this.encoder = encoder;
		this.protection = protection;
		this.consents = consents;
		this.audit = audit;
		this.events = events;
		this.clock = clock;
	}

	/**
	 * Регистрация по коду приглашения. Всё в одной транзакции: аккаунт, занятый код, согласия,
	 * запись в журнале. Не прошёл любой шаг — не остаётся ничего, и код можно использовать снова.
	 * <p>
	 * Код проверяется раньше телефона: без действующего кода ответ один — «код не подходит», и по
	 * нему не узнать, зарегистрирован ли номер. С действующим кодом ответ «номер занят» остаётся
	 * (человеку нужно понять, что аккаунт у него уже есть), но таких попыток на один код — пять.
	 */
	CurrentUser register(String inviteCode, String rawPhone, String password, boolean forRelative,
			Collection<Purpose> purposes) {
		var phone = PhoneNumber.parse(rawPhone)
			.orElseThrow(() -> ApiProblem.exception(HttpStatus.UNPROCESSABLE_CONTENT, "phone.invalid"));
		if (!purposes.contains(Purpose.PROFILE)) {
			throw ApiProblem.exception(HttpStatus.UNPROCESSABLE_CONTENT, "consent.required");
		}
		PasswordPolicy.requireFits(password);
		var code = String.valueOf(inviteCode).strip().toUpperCase(Locale.ROOT);
		var role = forRelative ? Role.REPRESENTATIVE : Role.PARTICIPANT;
		// Сначала дешёвая проверка кода, без блокировки: без действующего кода хеш пароля не считаем вовсе.
		// Иначе любой прохожий заставлял бы сервер считать bcrypt на каждый свой запрос
		if (!invites.usable(code, OffsetDateTime.now(clock))) {
			throw invalidInvite();
		}
		// Хеш — до транзакции: пока он считается, не заняты ни соединение с базой, ни строка кода
		var passwordHash = encoder.encode(password);
		try {
			return transactions.execute(status -> registerByInvite(code, role, phone, passwordHash, purposes));
		}
		catch (PhoneTaken e) {
			// Сама регистрация откатилась целиком; попытку считаем отдельно, уже после отката
			invites.countFailure(code);
			throw ApiProblem.exception(HttpStatus.CONFLICT, "phone.taken");
		}
	}

	private static RuntimeException invalidInvite() {
		return ApiProblem.exception(HttpStatus.CONFLICT, "invite.invalid");
	}

	private CurrentUser registerByInvite(String code, Role role, PhoneNumber phone, String passwordHash,
			Collection<Purpose> purposes) {
		var now = OffsetDateTime.now(clock);
		// Строка кода блокируется до конца транзакции: из двух регистраций по одному коду пройдёт одна.
		// Проверка выше её не заменяет — между ней и этой строкой код мог занять другой человек
		if (!invites.lockUsable(code, now)) {
			throw invalidInvite();
		}
		long id = insert(role, phone, passwordHash, null, now);
		invites.claim(code, id, now);
		consents.give(id, purposes);
		audit.record(id, "user.registered", "user", id);
		events.publishEvent(new UserRegistered(id, role));
		return new CurrentUser(id, role, null);
	}

	/** Аккаунт человека, принявшего анкету, которую начал родственник. */
	@Transactional
	public CurrentUser registerOwner(PhoneNumber phone, String password, Collection<Purpose> purposes) {
		if (!purposes.contains(Purpose.PROFILE)) {
			throw ApiProblem.exception(HttpStatus.UNPROCESSABLE_CONTENT, "consent.required");
		}
		PasswordPolicy.requireFits(password);
		// Хеш считается внутри транзакции вызывающего (принятие анкеты по ссылке родственника): сюда попадают
		// только с действующей ссылкой и один раз на анкету, так что удерживать тут нечего
		long id = insertOrRefuse(Role.PARTICIPANT, phone, encoder.encode(password), null, OffsetDateTime.now(clock));
		consents.give(id, purposes);
		audit.record(id, "user.registered", "user", id);
		events.publishEvent(new UserRegistered(id, Role.PARTICIPANT));
		return new CurrentUser(id, Role.PARTICIPANT, null);
	}

	/** Менеджера создаёт главный менеджер (или запуск приложения — первого главного). */
	@Transactional
	long createStaff(Long actorId, Role role, String rawPhone, String password, Sex managesSex) {
		var phone = PhoneNumber.parse(rawPhone)
			.orElseThrow(() -> ApiProblem.exception(HttpStatus.UNPROCESSABLE_CONTENT, "phone.invalid"));
		PasswordPolicy.requireFits(password);
		long id = insertOrRefuse(role, phone, encoder.encode(password), managesSex, OffsetDateTime.now(clock));
		audit.record(actorId, "staff.created", "user", id);
		return id;
	}

	private long insertOrRefuse(Role role, PhoneNumber phone, String passwordHash, Sex managesSex, OffsetDateTime now) {
		try {
			return insert(role, phone, passwordHash, managesSex, now);
		}
		catch (PhoneTaken e) {
			throw ApiProblem.exception(HttpStatus.CONFLICT, "phone.taken");
		}
	}

	private long insert(Role role, PhoneNumber phone, String passwordHash, Sex managesSex, OffsetDateTime now) {
		try {
			return users.insert(role, protection.seal(phone.value(), UserRepository.phoneContext()),
					protection.index(phone.value()), passwordHash, managesSex, now);
		}
		catch (DuplicateKeyException e) {
			throw new PhoneTaken();
		}
	}

}
