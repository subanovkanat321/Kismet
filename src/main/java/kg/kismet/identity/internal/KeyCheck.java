package kg.kismet.identity.internal;

import java.security.MessageDigest;
import java.util.function.Function;

import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.stereotype.Component;

import kg.kismet.shared.DataProtection;

/**
 * При старте проверяет, что ключи шифрования из окружения — те самые, которыми зашифрована база.
 *
 * <p>Зачем. Ключей в базе и в её резервной копии нет. Если базу восстановить на новом сервере
 * и ошибиться в ключе, приложение запустилось бы как ни в чём не бывало: войти никто не может
 * (отпечаток почты считается другим ключом), а новые анкеты шифруются уже вторым ключом —
 * через день в базе данные под двумя ключами, и разобрать их нельзя. Поэтому с неподходящим
 * ключом приложение не запускается вовсе.
 *
 * <p>Как. Берём почту одного аккаунта (в базе, где почты ещё ни у кого нет, — телефон): она должна
 * расшифроваться ({@code KISMET_DATA_KEY}), а её отпечаток — совпасть с записанным
 * ({@code KISMET_INDEX_KEY}). В пустой базе проверять нечего.
 *
 * <p>Когда. {@link SmartInitializingSingleton} срабатывает, когда все части приложения собраны
 * (миграции уже применены), но сервер ещё не принимает запросы. Сами ключи в текст ошибки не попадают.
 */
@Component
class KeyCheck implements SmartInitializingSingleton {

	private final UserRepository users;

	private final DataProtection protection;

	KeyCheck(UserRepository users, DataProtection protection) {
		this.users = users;
		this.protection = protection;
	}

	@Override
	public void afterSingletonsInstantiated() {
		var email = users.anyStoredEmail();
		if (email.isPresent()) {
			check(email.get(), UserRepository.emailContext(), value -> protection.index("email:" + value), "почта");
		}
		else {
			users.anyStoredPhone().ifPresent(phone -> check(phone, UserRepository.phoneContext(), protection::index, "телефон"));
		}
	}

	private void check(UserRepository.Stored stored, String context, Function<String, byte[]> index, String what) {
		String value;
		try {
			value = protection.open(stored.sealed(), context);
		}
		catch (IllegalStateException e) {
			throw new IllegalStateException(
					"KISMET_DATA_KEY не подходит к этой базе: " + what + " аккаунта не расшифровывается. "
							+ "Нужен тот же ключ, с которым база создавалась");
		}
		if (!MessageDigest.isEqual(index.apply(value), stored.index())) {
			throw new IllegalStateException(
					"KISMET_INDEX_KEY не подходит к этой базе: отпечаток (" + what + ") не совпадает с записанным. "
							+ "Нужен тот же ключ, с которым база создавалась");
		}
	}

}
