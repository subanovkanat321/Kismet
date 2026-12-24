package kg.kismet.identity.internal;

import java.nio.charset.StandardCharsets;

import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;

import kg.kismet.shared.ApiProblem;

/**
 * Длина пароля. bcrypt учитывает только первые 72 байта: более длинный пароль библиотека
 * хешировать отказывается (раньше это давало ошибку 500), а при сверке молча обрезает.
 * Русская буква занимает 2 байта, поэтому считаем байты, а не знаки.
 */
final class PasswordPolicy {

	static final int MAX_BYTES = 72;

	/** Самый короткий пароль сотрудника (у участника — 8 знаков). */
	static final int STAFF_MIN_LENGTH = 10;

	private PasswordPolicy() {
	}

	static boolean fits(String password) {
		return password != null && password.getBytes(StandardCharsets.UTF_8).length <= MAX_BYTES;
	}

	/** Новый пароль: слишком длинный не принимаем и говорим об этом прямо. */
	static void requireFits(String password) {
		if (!fits(password)) {
			throw ApiProblem.exception(HttpStatus.UNPROCESSABLE_CONTENT, "password.too_long");
		}
	}

	/** Сверка: слишком длинный пароль не подходит никогда, даже если совпали первые 72 байта. */
	static boolean matches(PasswordEncoder encoder, String password, String hash) {
		return encoder.matches(String.valueOf(password), hash) && fits(password);
	}

}
