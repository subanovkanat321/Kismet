package kg.kismet.identity.internal;

import java.security.SecureRandom;

/**
 * Одноразовые коды, которые менеджер диктует человеку по телефону: код приглашения и код сброса
 * пароля. Алфавит один на оба случая — без похожих на слух и на глаз знаков (0/O, 1/I/L).
 */
final class Codes {

	private static final String ALPHABET = "ABCDEFGHJKMNPQRSTUVWXYZ23456789";

	private static final SecureRandom RANDOM = new SecureRandom();

	private Codes() {
	}

	static String random(int length) {
		var code = new StringBuilder(length);
		for (int i = 0; i < length; i++) {
			code.append(ALPHABET.charAt(RANDOM.nextInt(ALPHABET.length())));
		}
		return code.toString();
	}

}
