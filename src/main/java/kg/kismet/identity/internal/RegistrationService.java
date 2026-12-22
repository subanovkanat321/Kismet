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

	RegistrationService(UserRepository users, InviteRepository invites, PasswordEncoder encoder,
			DataProtection protection, Consents consents, AuditLog audit, ApplicationEventPublisher events, Clock clock) {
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
	 */
	@Transactional
	CurrentUser register(String inviteCode, String rawPhone, String password, boolean forRelative,
			Collection<Purpose> purposes) {
		var phone = PhoneNumber.parse(rawPhone)
			.orElseThrow(() -> ApiProblem.exception(HttpStatus.UNPROCESSABLE_CONTENT, "phone.invalid"));
		if (!purposes.contains(Purpose.PROFILE)) {
			throw ApiProblem.exception(HttpStatus.UNPROCESSABLE_CONTENT, "consent.required");
		}
		var role = forRelative ? Role.REPRESENTATIVE : Role.PARTICIPANT;
		var now = OffsetDateTime.now(clock);
		long id = insert(role, phone, password, null, now);
		var code = String.valueOf(inviteCode).strip().toUpperCase(Locale.ROOT);
		if (!invites.claim(code, id, now)) {
			throw ApiProblem.exception(HttpStatus.CONFLICT, "invite.invalid");
		}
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
		long id = insert(Role.PARTICIPANT, phone, password, null, OffsetDateTime.now(clock));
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
		long id = insert(role, phone, password, managesSex, OffsetDateTime.now(clock));
		audit.record(actorId, "staff.created", "user", id);
		return id;
	}

	private long insert(Role role, PhoneNumber phone, String password, Sex managesSex, OffsetDateTime now) {
		try {
			return users.insert(role, protection.seal(phone.value(), UserRepository.phoneContext()),
					protection.index(phone.value()), encoder.encode(password), managesSex, now);
		}
		catch (DuplicateKeyException e) {
			throw ApiProblem.exception(HttpStatus.CONFLICT, "phone.taken");
		}
	}

}
