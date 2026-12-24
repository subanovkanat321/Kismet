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
import kg.kismet.shared.EmailAddress;
import kg.kismet.shared.PhoneNumber;
import kg.kismet.shared.Role;
import kg.kismet.shared.Sex;

/**
 * Регистрация в два шага. Сначала человек заполняет форму и просит код — на почту уходит письмо
 * с шестью цифрами. Потом присылает ту же форму вместе с кодом — и только тогда создаётся аккаунт.
 * <p>
 * Почему аккаунт не создаётся сразу, «неподтверждённым»: код приглашения одноразовый. Ошибись
 * человек в адресе на одну букву — приглашение было бы потрачено на аккаунт, в который никто не
 * войдёт. Пока код из письма не введён, в базе нет ничего, кроме отпечатка этого кода.
 */
@Service
public class RegistrationService {

	private final UserRepository users;

	private final InviteRepository invites;

	private final InviteRequestRepository inviteRequests;

	private final EmailCodes codes;

	private final PasswordEncoder encoder;

	private final DataProtection protection;

	private final Consents consents;

	private final AuditLog audit;

	private final ApplicationEventPublisher events;

	private final Clock clock;

	private final TransactionTemplate transactions;

	/** Почта или телефон уже у другого аккаунта. Своё исключение, чтобы отличить этот отказ от остальных. */
	private static final class Taken extends RuntimeException {

		private static final long serialVersionUID = 1L;

		private final String code;

		Taken(String code) {
			this.code = code;
		}

	}

	/** Код из письма уже погашен другим запросом (двойное нажатие кнопки). */
	private static final class CodeSpent extends RuntimeException {

		private static final long serialVersionUID = 1L;

	}

	/** То, что человек ввёл в форму регистрации, уже проверенное. */
	private record Form(String inviteCode, EmailAddress email, PhoneNumber phone, String password, Role role,
			Collection<Purpose> purposes) {
	}

	RegistrationService(UserRepository users, InviteRepository invites, InviteRequestRepository inviteRequests,
			EmailCodes codes, PasswordEncoder encoder, DataProtection protection, Consents consents, AuditLog audit,
			ApplicationEventPublisher events, Clock clock, TransactionTemplate transactions) {
		this.inviteRequests = inviteRequests;
		this.transactions = transactions;
		this.users = users;
		this.invites = invites;
		this.codes = codes;
		this.encoder = encoder;
		this.protection = protection;
		this.consents = consents;
		this.audit = audit;
		this.events = events;
		this.clock = clock;
	}

	/**
	 * Первый шаг: проверить форму и отправить на почту код.
	 * <p>
	 * Код приглашения проверяется раньше почты и телефона: без действующего приглашения ответ один —
	 * «код не подходит», и по нему не узнать, зарегистрированы ли адрес и номер. С действующим
	 * приглашением ответы «почта занята» и «номер занят» остаются (человеку нужно понять, что аккаунт
	 * у него уже есть), но таких попыток на одно приглашение — пять. Писем на одно приглашение — не
	 * больше {@link InviteRepository#MAX_CODES}: иначе по нему можно было бы слать письма кому угодно.
	 *
	 * @param language язык письма: {@code ky} или {@code ru}
	 */
	void sendCode(String inviteCode, String rawEmail, String rawPhone, String password, boolean forRelative,
			Collection<Purpose> purposes, String language) {
		var form = form(inviteCode, rawEmail, rawPhone, password, forRelative, purposes);
		String taken = users.findByEmailIndex(Emails.index(protection, form.email())).isPresent() ? "email.taken"
				: users.findByPhoneIndex(protection.index(form.phone().value())).isPresent() ? "phone.taken" : null;
		if (taken != null) {
			invites.countFailure(form.inviteCode());
			throw ApiProblem.exception(HttpStatus.CONFLICT, taken);
		}
		if (!invites.countCode(form.inviteCode())) {
			throw EmailCodes.tooMany(null);
		}
		try {
			codes.send(EmailCodes.Kind.REGISTRATION, form.email(), language);
		}
		catch (RuntimeException e) {
			// Письмо не ушло (слишком часто или почта не работает) — в счёт писем приглашения оно не идёт
			invites.uncountCode(form.inviteCode());
			throw e;
		}
	}

	/**
	 * Второй шаг: та же форма и код из письма. Всё в одной транзакции: аккаунт, занятое приглашение,
	 * согласия, запись в журнале, погашенный код. Не прошёл любой шаг — не остаётся ничего, и
	 * приглашение с кодом из письма можно использовать снова.
	 */
	CurrentUser register(String inviteCode, String rawEmail, String rawPhone, String password, boolean forRelative,
			Collection<Purpose> purposes, String emailCode) {
		var form = form(inviteCode, rawEmail, rawPhone, password, forRelative, purposes);
		var proof = codes.check(EmailCodes.Kind.REGISTRATION, form.email(), emailCode)
			.orElseThrow(RegistrationService::wrongCode);
		// Хеш — до транзакции: пока он считается, не заняты ни соединение с базой, ни строка приглашения.
		// И только после верного кода из письма: без него сервер не тратит на запрос десятую долю секунды
		var passwordHash = encoder.encode(form.password());
		try {
			return transactions.execute(status -> registerByInvite(form, passwordHash, proof));
		}
		catch (Taken e) {
			// Сама регистрация откатилась целиком; попытку считаем отдельно, уже после отката
			invites.countFailure(form.inviteCode());
			throw ApiProblem.exception(HttpStatus.CONFLICT, e.code);
		}
		catch (CodeSpent e) {
			throw wrongCode();
		}
	}

	/** Общая для обоих шагов проверка формы. Заканчивается дешёвой проверкой приглашения — без блокировки. */
	private Form form(String inviteCode, String rawEmail, String rawPhone, String password, boolean forRelative,
			Collection<Purpose> purposes) {
		var email = EmailAddress.parse(rawEmail)
			.orElseThrow(() -> ApiProblem.exception(HttpStatus.UNPROCESSABLE_CONTENT, "email.invalid"));
		var phone = PhoneNumber.parse(rawPhone)
			.orElseThrow(() -> ApiProblem.exception(HttpStatus.UNPROCESSABLE_CONTENT, "phone.invalid"));
		if (!purposes.contains(Purpose.PROFILE)) {
			throw ApiProblem.exception(HttpStatus.UNPROCESSABLE_CONTENT, "consent.required");
		}
		PasswordPolicy.requireFits(password);
		var code = String.valueOf(inviteCode).strip().toUpperCase(Locale.ROOT);
		if (!invites.usable(code, OffsetDateTime.now(clock))) {
			throw invalidInvite();
		}
		return new Form(code, email, phone, password, forRelative ? Role.REPRESENTATIVE : Role.PARTICIPANT, purposes);
	}

	private static RuntimeException invalidInvite() {
		return ApiProblem.exception(HttpStatus.CONFLICT, "invite.invalid");
	}

	private static RuntimeException wrongCode() {
		return ApiProblem.exception(HttpStatus.UNPROCESSABLE_CONTENT, "email.code_invalid");
	}

	private CurrentUser registerByInvite(Form form, String passwordHash, EmailCodes.Proof proof) {
		var now = OffsetDateTime.now(clock);
		// Строка приглашения блокируется до конца транзакции: из двух регистраций по одному приглашению
		// пройдёт одна. Проверка в form() её не заменяет — между ней и этой строкой приглашение мог занять другой
		if (!invites.lockUsable(form.inviteCode(), now)) {
			throw invalidInvite();
		}
		long id = insert(form.role(), form.email(), form.phone(), passwordHash, null, now);
		invites.claim(form.inviteCode(), id, now);
		// Код выдавали по заявке на приглашение — она своё дело сделала, имя и телефон в ней больше не нужны
		inviteRequests.deleteByInvite(form.inviteCode());
		consents.give(id, form.purposes());
		audit.record(id, "user.registered", "user", id);
		events.publishEvent(new UserRegistered(id, form.role()));
		if (!codes.spend(proof)) {
			throw new CodeSpent();
		}
		return new CurrentUser(id, form.role(), null);
	}

	/**
	 * Аккаунт человека, принявшего анкету, которую начал родственник. Почту он подтвердил кодом
	 * из письма: {@code proof} гасится в транзакции вызывающего вместе с созданием аккаунта.
	 */
	@Transactional
	public CurrentUser registerOwner(EmailAddress email, PhoneNumber phone, String password, Collection<Purpose> purposes,
			EmailCodes.Proof proof) {
		if (!purposes.contains(Purpose.PROFILE)) {
			throw ApiProblem.exception(HttpStatus.UNPROCESSABLE_CONTENT, "consent.required");
		}
		PasswordPolicy.requireFits(password);
		// Хеш считается внутри транзакции вызывающего (принятие анкеты по ссылке родственника): сюда попадают
		// только с действующей ссылкой, верным кодом из письма и один раз на анкету, так что удерживать тут нечего
		long id = insertOrRefuse(Role.PARTICIPANT, email, phone, encoder.encode(password), null, OffsetDateTime.now(clock));
		consents.give(id, purposes);
		audit.record(id, "user.registered", "user", id);
		events.publishEvent(new UserRegistered(id, Role.PARTICIPANT));
		if (!codes.spend(proof)) {
			throw wrongCode();
		}
		return new CurrentUser(id, Role.PARTICIPANT, null);
	}

	/**
	 * Менеджера создаёт главный менеджер (или запуск приложения — первого главного). Почту менеджера
	 * кодом не подтверждаем: её вводит главный менеджер, а не сам человек, и телефон менеджеру не нужен.
	 */
	@Transactional
	long createStaff(Long actorId, Role role, String rawEmail, String password, Sex managesSex) {
		var email = EmailAddress.parse(rawEmail)
			.orElseThrow(() -> ApiProblem.exception(HttpStatus.UNPROCESSABLE_CONTENT, "email.invalid"));
		PasswordPolicy.requireFits(password);
		long id = insertOrRefuse(role, email, null, encoder.encode(password), managesSex, OffsetDateTime.now(clock));
		audit.record(actorId, "staff.created", "user", id);
		return id;
	}

	/**
	 * Задать почту и пароль сотруднику, у которого почты ещё нет (аккаунт создан до входа по почте).
	 *
	 * @return {@code false} — эта почта уже у другого аккаунта, ничего не изменено
	 */
	@Transactional
	boolean giveStaffEmail(long userId, EmailAddress email, String password) {
		if (users.findByEmailIndex(Emails.index(protection, email)).isPresent()) {
			return false;
		}
		users.setEmail(userId, Emails.seal(protection, email), Emails.index(protection, email));
		users.setPassword(userId, encoder.encode(password), false);
		audit.record(null, "staff.email_set", "user", userId);
		return true;
	}

	private long insertOrRefuse(Role role, EmailAddress email, PhoneNumber phone, String passwordHash, Sex managesSex,
			OffsetDateTime now) {
		try {
			return insert(role, email, phone, passwordHash, managesSex, now);
		}
		catch (Taken e) {
			throw ApiProblem.exception(HttpStatus.CONFLICT, e.code);
		}
	}

	private long insert(Role role, EmailAddress email, PhoneNumber phone, String passwordHash, Sex managesSex,
			OffsetDateTime now) {
		try {
			return users.insert(role, Emails.seal(protection, email), Emails.index(protection, email),
					phone == null ? null : protection.seal(phone.value(), UserRepository.phoneContext()),
					phone == null ? null : protection.index(phone.value()), passwordHash, managesSex, now);
		}
		catch (DuplicateKeyException e) {
			// В базе два правила «один на аккаунт» — почта и телефон. Какое сработало, видно по имени правила
			// в тексте ошибки базы; сам текст дальше не идёт
			throw new Taken(String.valueOf(e.getMessage()).contains(UserRepository.EMAIL_UNIQUE) ? "email.taken"
					: "phone.taken");
		}
	}

}
