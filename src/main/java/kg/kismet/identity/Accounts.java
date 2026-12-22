package kg.kismet.identity;

import java.util.Collection;
import java.util.Optional;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import kg.kismet.audit.AuditLog;
import kg.kismet.consent.Purpose;
import kg.kismet.identity.internal.RegistrationService;
import kg.kismet.identity.internal.Sessions;
import kg.kismet.identity.internal.UserRepository;
import kg.kismet.shared.CurrentUser;
import kg.kismet.shared.DataProtection;
import kg.kismet.shared.PhoneNumber;
import kg.kismet.shared.Role;

/** То, что другим модулям можно знать об аккаунтах и делать с ними. */
@Service
public class Accounts {

	private final UserRepository users;

	private final DataProtection protection;

	private final Sessions sessions;

	private final AuditLog audit;

	private final RegistrationService registration;

	Accounts(UserRepository users, DataProtection protection, Sessions sessions, AuditLog audit,
			RegistrationService registration) {
		this.registration = registration;
		this.users = users;
		this.protection = protection;
		this.sessions = sessions;
		this.audit = audit;
	}

	public Optional<Role> roleOf(long userId) {
		return users.findById(userId).map(UserRepository.UserRow::role);
	}

	/**
	 * Расшифрованный телефон. Вызывающий модуль сам отвечает за право его видеть
	 * и записывает открытие в журнал.
	 */
	public Optional<PhoneNumber> phoneOf(long userId) {
		return users.findById(userId)
			// У удалённого аккаунта телефона больше нет
			.filter(user -> !user.phoneSealed().isEmpty())
			.map(user -> new PhoneNumber(protection.open(user.phoneSealed(), UserRepository.phoneContext())));
	}

	public boolean phoneRegistered(PhoneNumber phone) {
		return users.findByPhoneIndex(protection.index(phone.value())).isPresent();
	}

	/**
	 * Аккаунт человека, принявшего анкету от родственника. Кода приглашения не нужно:
	 * его уже потратил родственник при своей регистрации.
	 */
	@Transactional
	public CurrentUser createParticipant(PhoneNumber phone, String password, Collection<Purpose> consents) {
		return registration.registerOwner(phone, password, consents);
	}

	/** Открывает вход (сессию) для только что созданного аккаунта. */
	public void signIn(CurrentUser user, HttpServletRequest request, HttpServletResponse response) {
		sessions.open(user, request, response);
	}

	/** Блокирует аккаунт и закрывает все его входы. */
	@Transactional
	public void block(long actorId, long userId) {
		users.setStatus(userId, "BLOCKED");
		sessions.closeAll(userId);
		audit.record(actorId, "user.blocked", "user", userId);
	}

	@Transactional
	public void unblock(long actorId, long userId) {
		users.setStatus(userId, "ACTIVE");
		audit.record(actorId, "user.unblocked", "user", userId);
	}

}
