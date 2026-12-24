package kg.kismet.identity.internal;

import kg.kismet.shared.DataProtection;
import kg.kismet.shared.EmailAddress;

/** Как почта лежит в базе: зашифрованной и отпечатком для поиска — так же, как телефон. */
public final class Emails {

	private Emails() {
	}

	public static String seal(DataProtection protection, EmailAddress email) {
		return protection.seal(email.value(), UserRepository.emailContext());
	}

	public static EmailAddress open(DataProtection protection, String sealed) {
		return new EmailAddress(protection.open(sealed, UserRepository.emailContext()));
	}

	/** Отпечаток для поиска аккаунта по почте. С приставкой: отпечаток почты никогда не совпадёт с отпечатком телефона. */
	public static byte[] index(DataProtection protection, EmailAddress email) {
		return protection.index("email:" + email.value());
	}

}
