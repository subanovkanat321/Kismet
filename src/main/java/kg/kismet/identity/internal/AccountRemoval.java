package kg.kismet.identity.internal;

import java.security.SecureRandom;
import java.util.List;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import kg.kismet.audit.AuditLog;
import kg.kismet.consent.Consents;
import kg.kismet.consent.Purpose;
import kg.kismet.identity.AccountDeleted;
import kg.kismet.shared.ApiProblem;
import kg.kismet.shared.CurrentUser;

/**
 * Удаление аккаунта самим человеком. Отзываются все согласия (по ним стираются анкета, ответы
 * и фото), закрываются входы, из строки аккаунта стираются телефон и пароль. Сама строка
 * остаётся: на её номер ссылаются журнал действий и коды приглашения, а личных данных в ней нет.
 */
@Service
public class AccountRemoval {

	private static final SecureRandom RANDOM = new SecureRandom();

	private final UserRepository users;

	private final Sessions sessions;

	private final Consents consents;

	private final PasswordEncoder encoder;

	private final JdbcClient jdbc;

	private final AuditLog audit;

	private final ApplicationEventPublisher events;

	private final TransactionTemplate transactions;

	AccountRemoval(UserRepository users, Sessions sessions, Consents consents, PasswordEncoder encoder, JdbcClient jdbc,
			AuditLog audit, ApplicationEventPublisher events, TransactionTemplate transactions) {
		this.transactions = transactions;
		this.users = users;
		this.sessions = sessions;
		this.consents = consents;
		this.encoder = encoder;
		this.jdbc = jdbc;
		this.audit = audit;
		this.events = events;
	}

	void deleteOwn(CurrentUser user, String password) {
		var row = users.findById(user.id()).orElseThrow();
		if (row.role().isStaff()) {
			// Менеджера убирает главный менеджер: за ним остаются дела и записи в журнале
			throw ApiProblem.exception(HttpStatus.FORBIDDEN, "access.denied");
		}
		// Пароль сверяется до транзакции (bcrypt — десятая доля секунды, база в это время не нужна)
		if (!PasswordPolicy.matches(encoder, password, row.passwordHash())) {
			throw ApiProblem.exception(HttpStatus.UNPROCESSABLE_CONTENT, "password.wrong");
		}
		// Через TransactionTemplate, а не вызовом erase(): вызов своего же метода идёт мимо прокси Spring,
		// и @Transactional на нём не сработал бы — удаление распалось бы на отдельные команды
		transactions.executeWithoutResult(tx -> erase(user.id(), "account.deleted"));
	}

	/** Само удаление. Вызывается и заново, если удалённый аккаунт вернулся с резервной копией базы. */
	@Transactional
	public void erase(long userId, String action) {
		// Сначала согласие на анкету: по нему анкета стирается целиком, остальным стирать уже нечего
		for (var purpose : List.of(Purpose.PROFILE, Purpose.RELIGION, Purpose.HEALTH, Purpose.PHOTO)) {
			consents.withdraw(userId, purpose);
		}
		events.publishEvent(new AccountDeleted(userId));
		jdbc.sql("delete from password_resets where user_id = :user").param("user", userId).update();
		var freshIndex = new byte[32];
		RANDOM.nextBytes(freshIndex);
		users.anonymize(userId, freshIndex);
		sessions.closeAll(userId);
		audit.record(userId, action, "user", userId);
	}

	@RestController
	static class Controller {

		private final AccountRemoval removal;

		Controller(AccountRemoval removal) {
			this.removal = removal;
		}

		record DeleteRequest(@NotBlank String password) {
		}

		/** Пароль спрашиваем ещё раз: удаление нельзя отменить, а телефон мог оказаться в чужих руках. */
		@PostMapping("/api/v1/auth/account/delete")
		@ResponseStatus(HttpStatus.NO_CONTENT)
		void delete(@AuthenticationPrincipal CurrentUser user, @Valid @RequestBody DeleteRequest body,
				HttpServletRequest request) {
			removal.deleteOwn(user, body.password());
			var session = request.getSession(false);
			if (session != null) {
				session.invalidate();
			}
			SecurityContextHolder.clearContext();
		}

	}

}
