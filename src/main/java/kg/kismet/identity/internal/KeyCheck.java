package kg.kismet.identity.internal;

import java.security.MessageDigest;

import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.stereotype.Component;

import kg.kismet.shared.DataProtection;

/**
 * При старте проверяет, что ключи шифрования из окружения — те самые, которыми зашифрована база.
 *
 * <p>Зачем. Ключей в базе и в её резервной копии нет. Если базу восстановить на новом сервере
 * и ошибиться в ключе, приложение запустилось бы как ни в чём не бывало: войти никто не может
 * (отпечаток телефона считается другим ключом), а новые анкеты шифруются уже вторым ключом —
 * через день в базе данные под двумя ключами, и разобрать их нельзя. Поэтому с неподходящим
 * ключом приложение не запускается вовсе.
 *
 * <p>Как. Берём телефон одного аккаунта: он должен расшифроваться ({@code KISMET_DATA_KEY}),
 * а его отпечаток — совпасть с записанным ({@code KISMET_INDEX_KEY}). В пустой базе проверять нечего.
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
		users.anyStoredPhone().ifPresent(stored -> {
			String phone;
			try {
				phone = protection.open(stored.sealed(), UserRepository.phoneContext());
			}
			catch (IllegalStateException e) {
				throw new IllegalStateException(
						"KISMET_DATA_KEY не подходит к этой базе: телефон аккаунта не расшифровывается. "
								+ "Нужен тот же ключ, с которым база создавалась");
			}
			if (!MessageDigest.isEqual(protection.index(phone), stored.index())) {
				throw new IllegalStateException(
						"KISMET_INDEX_KEY не подходит к этой базе: отпечаток телефона не совпадает с записанным. "
								+ "Нужен тот же ключ, с которым база создавалась");
			}
		});
	}

}
