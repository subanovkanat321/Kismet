package kg.kismet.identity.internal;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import kg.kismet.audit.AuditLog;
import kg.kismet.shared.ApiProblem;
import kg.kismet.shared.DataProtection;
import kg.kismet.shared.PhoneNumber;

/**
 * Свой телефон: посмотреть и исправить, пока менеджер не подтвердил его звонком.
 * <p>
 * Номер человек вписывает при регистрации сам, и опечатка в нём обнаруживается, только когда
 * менеджер не может дозвониться. После подтверждения номер здесь не меняется: по нему человека
 * уже проверили, и новый номер пришлось бы проверять заново.
 */
@Component
class PhoneChange {

	/**
	 * Сколько раз можно пробовать исправить номер. Ответ «номер занят» выдаёт, что такой номер на
	 * сайте есть, поэтому попыток мало — как и при регистрации, где их пять на одно приглашение.
	 */
	static final int MAX_CHANGES = 5;

	/**
	 * @param phone номер в международном виде; пусто — телефона у аккаунта нет
	 * @param changesLeft сколько раз номер ещё можно исправить; у подтверждённого номера — ноль
	 */
	record View(String phone, boolean confirmed, int changesLeft) {
	}

	private final UserRepository users;

	private final DataProtection protection;

	private final PasswordEncoder encoder;

	private final AuditLog audit;

	private final TransactionTemplate transactions;

	PhoneChange(UserRepository users, DataProtection protection, PasswordEncoder encoder, AuditLog audit,
			TransactionTemplate transactions) {
		this.users = users;
		this.protection = protection;
		this.encoder = encoder;
		this.audit = audit;
		this.transactions = transactions;
	}

	View view(long userId) {
		var row = users.findById(userId).orElseThrow();
		boolean confirmed = row.phoneConfirmedAt() != null;
		return new View(phoneOf(row), confirmed, confirmed ? 0 : changesLeft(row.phoneChanges()));
	}

	/**
	 * Пароль спрашиваем ещё раз, как при смене пароля: по этому номеру человеку будут звонить, и
	 * подменить его с чужого открытого входа не должно быть просто.
	 */
	View change(long userId, String rawPhone, String password) {
		var phone = PhoneNumber.parse(rawPhone)
			.orElseThrow(() -> ApiProblem.exception(HttpStatus.UNPROCESSABLE_CONTENT, "phone.invalid"));
		var row = users.findById(userId).orElseThrow();
		if (!PasswordPolicy.matches(encoder, password, row.passwordHash())) {
			throw ApiProblem.exception(HttpStatus.UNPROCESSABLE_CONTENT, "password.wrong");
		}
		if (row.phoneConfirmedAt() != null) {
			throw confirmed();
		}
		if (phone.value().equals(phoneOf(row))) {
			return new View(phone.value(), false, changesLeft(row.phoneChanges()));
		}
		// Попытка считается до самой замены и отдельно от неё: отказ «номер занят» откатывает замену,
		// а счёт должен остаться
		if (!users.countPhoneChange(userId, MAX_CHANGES)) {
			throw ApiProblem.exception(HttpStatus.CONFLICT, "phone.changes_spent");
		}
		try {
			transactions.executeWithoutResult(status -> {
				// Строка читалась без блокировки: за это мгновение менеджер мог подтвердить прежний номер
				if (!users.changePhone(userId, protection.seal(phone.value(), UserRepository.phoneContext()),
						protection.index(phone.value()))) {
					throw confirmed();
				}
				audit.record(userId, "user.phone_changed", "user", userId);
			});
		}
		catch (DuplicateKeyException e) {
			throw ApiProblem.exception(HttpStatus.CONFLICT, "phone.taken");
		}
		return new View(phone.value(), false, changesLeft(row.phoneChanges() + 1));
	}

	private static int changesLeft(int used) {
		return Math.max(0, MAX_CHANGES - used);
	}

	private String phoneOf(UserRepository.UserRow row) {
		return row.phoneSealed() == null ? null : protection.open(row.phoneSealed(), UserRepository.phoneContext());
	}

	private static RuntimeException confirmed() {
		return ApiProblem.exception(HttpStatus.CONFLICT, "phone.confirmed");
	}

}
