package kg.kismet.identity.internal;

import java.nio.ByteBuffer;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Instant;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * Одноразовые коды по времени (TOTP, RFC 6238) — второй шаг входа менеджера. Тот же алгоритм,
 * что в Google Authenticator: HMAC-SHA1 от номера 30-секундного окна, 6 цифр. Секрет знают
 * только сервер и приложение на телефоне, поэтому украденного пароля для входа мало.
 */
final class Totp {

	private static final String BASE32 = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567";

	private static final SecureRandom RANDOM = new SecureRandom();

	private Totp() {
	}

	/** Новый секрет: 20 случайных байт в base32 (так его вводят в приложение). */
	static String newSecret() {
		var bytes = new byte[20];
		RANDOM.nextBytes(bytes);
		var text = new StringBuilder();
		int buffer = 0;
		int bits = 0;
		for (byte b : bytes) {
			buffer = (buffer << 8) | (b & 0xff);
			bits += 8;
			while (bits >= 5) {
				text.append(BASE32.charAt((buffer >> (bits - 5)) & 31));
				bits -= 5;
			}
		}
		return text.toString();
	}

	/** Код подходит, если совпал с текущим окном или соседним: часы телефона могут отставать. */
	static boolean matches(String secret, String code, Instant now) {
		if (code == null || !code.matches("\\d{6}")) {
			return false;
		}
		long window = now.getEpochSecond() / 30;
		boolean ok = false;
		for (long w = window - 1; w <= window + 1; w++) {
			// Без раннего выхода и через isEqual: время ответа не подсказывает, какая часть кода верна
			ok |= MessageDigest.isEqual(code(secret, w).getBytes(), code.getBytes());
		}
		return ok;
	}

	static String code(String secret, long window) {
		try {
			var mac = Mac.getInstance("HmacSHA1");
			mac.init(new SecretKeySpec(decode(secret), "HmacSHA1"));
			var hash = mac.doFinal(ByteBuffer.allocate(8).putLong(window).array());
			int offset = hash[hash.length - 1] & 0xf;
			int binary = ((hash[offset] & 0x7f) << 24) | ((hash[offset + 1] & 0xff) << 16)
					| ((hash[offset + 2] & 0xff) << 8) | (hash[offset + 3] & 0xff);
			return String.format("%06d", binary % 1_000_000);
		}
		catch (GeneralSecurityException e) {
			throw new IllegalStateException("TOTP: " + e.getClass().getSimpleName());
		}
	}

	private static byte[] decode(String secret) {
		var out = ByteBuffer.allocate(secret.length() * 5 / 8);
		int buffer = 0;
		int bits = 0;
		for (char c : secret.toCharArray()) {
			buffer = (buffer << 5) | BASE32.indexOf(c);
			bits += 5;
			if (bits >= 8) {
				out.put((byte) (buffer >> (bits - 8)));
				bits -= 8;
			}
		}
		return out.array();
	}

}
