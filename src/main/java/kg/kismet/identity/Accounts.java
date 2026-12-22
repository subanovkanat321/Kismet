package kg.kismet.identity;

import java.util.Optional;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import kg.kismet.audit.AuditLog;
import kg.kismet.identity.internal.Sessions;
import kg.kismet.identity.internal.UserRepository;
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

	Accounts(UserRepository users, DataProtection protection, Sessions sessions, AuditLog audit) {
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
			.map(user -> new PhoneNumber(protection.open(user.phoneSealed(), UserRepository.phoneContext())));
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
