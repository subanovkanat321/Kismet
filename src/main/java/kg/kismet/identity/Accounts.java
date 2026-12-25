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
import kg.kismet.identity.internal.EmailCodes;
import kg.kismet.identity.internal.Emails;
import kg.kismet.identity.internal.RegistrationService;
import kg.kismet.identity.internal.Sessions;
import kg.kismet.identity.internal.UserRepository;
import kg.kismet.shared.CurrentUser;
import kg.kismet.shared.DataProtection;
import kg.kismet.shared.EmailAddress;
import kg.kismet.shared.PhoneNumber;

/** То, что другим модулям можно знать об аккаунтах и делать с ними. */
@Service
public class Accounts {

	private final UserRepository users;

	private final DataProtection protection;

	private final Sessions sessions;

	private final AuditLog audit;

	private final RegistrationService registration;

	private final AccountRemoval removal;

	private final EmailCodes codes;

	Accounts(UserRepository users, DataProtection protection, Sessions sessions, AuditLog audit,
			RegistrationService registration, AccountRemoval removal, EmailCodes codes) {
		this.codes = codes;
		this.removal = removal;
		this.registration = registration;
		this.users = users;
		this.protection = protection;
		this.sessions = sessions;
		this.audit = audit;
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
			// У удалённого аккаунта и у менеджера телефона нет
			.filter(user -> user.phoneSealed() != null)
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
		// «Жив» — значит, в строке ещё есть чем войти или куда позвонить
		boolean returned = users.findById(userId)
			.filter(user -> user.emailSealed() != null || user.phoneSealed() != null)
			.isPresent()
				&& users.createdAt(userId).filter(createdAt::isEqual).isPresent();
		if (returned) {
			removal.erase(userId, "account.erased_again");
		}
		return returned;
	}

	/**
	 * Когда менеджер подтвердил телефон звонком. Пусто — номер ещё не подтверждён (или аккаунта нет).
	 */
	public Optional<OffsetDateTime> phoneConfirmedAt(long userId) {
		return users.findById(userId).map(UserRepository.UserRow::phoneConfirmedAt);
	}

	/**
	 * Менеджер дозвонился по номеру. Вызывающий модуль сам отвечает за право это отметить
	 * и записывает отметку в журнал.
	 *
	 * @param called номер, по которому менеджер звонил. Если у аккаунта номер уже другой (человек
	 * изменил его, пока шёл звонок), отметка не ставится: новый номер никто не проверял
	 * @return {@code false} — номер уже подтверждён, номер уже другой или телефона у аккаунта нет
	 */
	public boolean confirmPhone(long userId, PhoneNumber called, OffsetDateTime now) {
		return users.confirmPhone(userId, protection.index(called.value()), now);
	}

	/**
	 * Куда и на каком языке писать участнику.
	 *
	 * @param language {@code ru} или {@code ky}: язык, на котором человек пользуется сайтом
	 */
	public record Mailbox(EmailAddress email, String language) {
	}

	/**
	 * Почта участника — для писем, которые сервер отправляет сам, а не в ответ на запрос человека.
	 * Пусто — писать некому: аккаунт удалён или закрыт, либо это сотрудник (кабинета участника,
	 * куда зовёт письмо, у него нет).
	 */
	public Optional<Mailbox> participantMailbox(long userId) {
		return users.findById(userId)
			.filter(user -> user.active() && !user.role().isStaff() && user.emailSealed() != null)
			.map(user -> new Mailbox(Emails.open(protection, user.emailSealed()), user.language()));
	}

	public boolean phoneRegistered(PhoneNumber phone) {
		return users.findByPhoneIndex(protection.index(phone.value())).isPresent();
	}

	/** Почта подтверждена кодом из письма; код ещё не погашен. Что внутри, другим модулям знать не нужно. */
	public static final class ConfirmedEmail {

		private final EmailAddress email;

		private final EmailCodes.Proof proof;

		private ConfirmedEmail(EmailAddress email, EmailCodes.Proof proof) {
			this.email = email;
			this.proof = proof;
		}

	}

	/**
	 * Отправить на почту письмо с кодом подтверждения — тем же, что при обычной регистрации.
	 * Занят ли адрес, здесь не проверяется: вызывающий сам решает, можно ли об этом говорить.
	 *
	 * @param language язык письма: {@code ky} или {@code ru}
	 */
	public void sendEmailCode(EmailAddress email, String language) {
		codes.send(EmailCodes.Kind.REGISTRATION, email, language);
	}

	/**
	 * Проверить код из письма. Попытка тратится в любом случае (их пять на один код).
	 *
	 * @return пусто — код не подошёл
	 */
	public Optional<ConfirmedEmail> confirmEmail(EmailAddress email, String code) {
		return codes.check(EmailCodes.Kind.REGISTRATION, email, code).map(proof -> new ConfirmedEmail(email, proof));
	}

	public boolean emailRegistered(EmailAddress email) {
		return users.findByEmailIndex(Emails.index(protection, email)).isPresent();
	}

	/**
	 * Аккаунт человека, принявшего анкету от родственника. Кода приглашения не нужно:
	 * его уже потратил родственник при своей регистрации. Код из письма гасится здесь же,
	 * в транзакции вызывающего: не создался аккаунт — код остаётся действующим.
	 */
	@Transactional
	public CurrentUser createParticipant(ConfirmedEmail confirmed, PhoneNumber phone, String password,
			Collection<Purpose> consents) {
		return registration.registerOwner(confirmed.email, phone, password, consents, confirmed.proof);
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
