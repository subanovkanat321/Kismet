package kg.kismet.shared;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;

import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Шифрование чувствительных полей до записи в базу (телефон, здоровье, ответы о религии)
 * и отпечаток для поиска по зашифрованному значению. По образцу {@code SecretBox} из dental.
 * <p>
 * {@link #seal}: AES-256-GCM, строка {@code v1.<base64url(IV 12 байт ‖ шифротекст ‖ тег)>}.
 * IV каждый раз новый. «Контекст» ({@code users.phone:42}) привязывает шифротекст к месту:
 * строка, переписанная в чужую запись или другую колонку, не расшифруется.
 * <p>
 * {@link #index}: HMAC-SHA256 отдельным ключом. Одинаковые значения дают одинаковый отпечаток —
 * по нему можно искать и ставить unique. Без ключа перебором номеров отпечаток не подобрать
 * (у обычного SHA-256 номеров всего миллиард — подбирается за минуты).
 * <p>
 * Ключи — только из окружения. В базе и её резервной копии их нет.
 */
@Component
public class DataProtection {

	private static final String VERSION = "v1.";

	private static final int IV = 12;

	private final SecureRandom random = new SecureRandom();

	private final SecretKeySpec dataKey;

	private final SecretKeySpec indexKey;

	public DataProtection(@Value("${kismet.crypto.data-key}") String dataKey,
			@Value("${kismet.crypto.index-key}") String indexKey) {
		this.dataKey = new SecretKeySpec(key(dataKey, "KISMET_DATA_KEY"), "AES");
		this.indexKey = new SecretKeySpec(key(indexKey, "KISMET_INDEX_KEY"), "HmacSHA256");
	}

	private static byte[] key(String base64, String name) {
		byte[] bytes;
		try {
			bytes = Base64.getDecoder().decode(base64 == null ? "" : base64.strip());
		}
		catch (IllegalArgumentException e) {
			bytes = new byte[0];
		}
		if (bytes.length != 32) {
			// Значение ключа в текст ошибки не попадает
			throw new IllegalStateException(name + ": нужен ключ — 32 случайных байта в base64 (openssl rand -base64 32)");
		}
		return bytes;
	}

	public String seal(String plain, String context) {
		var iv = new byte[IV];
		random.nextBytes(iv);
		try {
			var cipher = Cipher.getInstance("AES/GCM/NoPadding");
			cipher.init(Cipher.ENCRYPT_MODE, dataKey, new GCMParameterSpec(128, iv));
			cipher.updateAAD(context.getBytes(StandardCharsets.UTF_8));
			var encrypted = cipher.doFinal(plain.getBytes(StandardCharsets.UTF_8));
			var all = ByteBuffer.allocate(IV + encrypted.length).put(iv).put(encrypted).array();
			return VERSION + Base64.getUrlEncoder().withoutPadding().encodeToString(all);
		}
		catch (GeneralSecurityException e) {
			throw new IllegalStateException("Шифрование не удалось: " + e.getClass().getSimpleName());
		}
	}

	/** Бросает исключение, если строка повреждена, подменена, из другого места или зашифрована другим ключом. */
	public String open(String sealed, String context) {
		try {
			if (sealed == null || !sealed.startsWith(VERSION)) {
				throw new GeneralSecurityException();
			}
			var all = Base64.getUrlDecoder().decode(sealed.substring(VERSION.length()));
			var cipher = Cipher.getInstance("AES/GCM/NoPadding");
			cipher.init(Cipher.DECRYPT_MODE, dataKey, new GCMParameterSpec(128, all, 0, IV));
			cipher.updateAAD(context.getBytes(StandardCharsets.UTF_8));
			return new String(cipher.doFinal(all, IV, all.length - IV), StandardCharsets.UTF_8);
		}
		catch (IllegalArgumentException | GeneralSecurityException e) {
			throw new IllegalStateException("Не удалось расшифровать поле " + context.replaceAll(":.*", ""));
		}
	}

	public byte[] index(String value) {
		try {
			var mac = Mac.getInstance("HmacSHA256");
			mac.init(indexKey);
			return mac.doFinal(value.getBytes(StandardCharsets.UTF_8));
		}
		catch (GeneralSecurityException e) {
			throw new IllegalStateException("Отпечаток не посчитан: " + e.getClass().getSimpleName());
		}
	}

}
