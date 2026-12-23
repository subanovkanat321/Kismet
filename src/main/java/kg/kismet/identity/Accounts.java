package kg.kismet.identity;

import java.time.OffsetDateTime;
import java.util.Collection;
import java.util.Optional;
import java.util.Set;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import kg.kismet.audit.AuditLog;
import kg.kismet.consent.Purpose;
import kg.kismet.identity.internal.AccountRemoval;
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

	private final AccountRemoval removal;

	Accounts(UserRepository users, DataProtection protection, Sessions sessions, AuditLog audit,
			RegistrationService registration, AccountRemoval removal) {
		this.removal = removal;
		this.registration = registration;
		this.users = users;
		this.protection = protection;
		this.sessions = sessions;
		this.audit = audit;
	}

	public Optional<Role> roleOf(long userId) {
		return users.findById(userId).map(UserRepository.UserRow::role);
	}

	/** Кто из этих людей — сотрудник сервиса (менеджер или главный менеджер). Один запрос на весь список. */
	public Set<Long> staffAmong(Collection<Long> userIds) {
		return userIds.isEmpty() ? Set.of() : users.findStaffIds(userIds);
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

	/**
	 * Когда аккаунт создан. Вместе с номером отличает аккаунт от другого с тем же номером:
	 * после восстановления базы из копии номера выдаются заново.
	 */
	public Optional<OffsetDateTime> createdAt(long userId) {
		return users.createdAt(userId);
	}

	/**
	 * Удалить аккаунт заново: он был удалён, но вернулся с резервной копией базы (журнал удалений).
	 *
	 * @return {@code false} — такого аккаунта нет или он и так удалён
	 */
	@Transactional
	public boolean eraseAgain(long userId, OffsetDateTime createdAt) {
		boolean returned = users.findById(userId).filter(user -> !user.phoneSealed().isEmpty()).isPresent()
				&& users.createdAt(userId).filter(createdAt::isEqual).isPresent();
		if (returned) {
			removal.erase(userId, "account.erased_again");
		}
		return returned;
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
