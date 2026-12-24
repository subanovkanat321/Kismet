package kg.kismet.identity.internal;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Base64;
import java.util.Optional;

import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.http.ResponseCookie;
import org.springframework.stereotype.Component;

import kg.kismet.shared.DataProtection;
import kg.kismet.shared.EmailAddress;

/**
 * «Знакомый браузер»: после успешного входа браузер получает cookie-метку, подписанную ключом
 * сервера. У такого браузера свой счётчик неудачных входов.
 * <p>
 * Зачем: общий счётчик на аккаунт позволял постороннему пятью ошибками закрыть вход хозяину.
 * Теперь ошибки посторонних задерживают только незнакомые браузеры; устройство, с которого человек
 * уже входил, продолжает работать. Адрес (IP) для этого не годится: у мобильного оператора
 * за одним адресом сидят тысячи людей.
 * <p>
 * Метка — случайное число и его подпись (HMAC) вместе с номером аккаунта. Подделать её без ключа
 * нельзя, а украденная даёт только отдельный счётчик попыток, но не вход.
 */
@Component
class Devices {

	static final String COOKIE = "kismet_device";

	private static final Duration KEPT = Duration.ofDays(400);

	private static final SecureRandom RANDOM = new SecureRandom();

	private final DataProtection protection;

	Devices(DataProtection protection) {
		this.protection = protection;
	}

	/** Ключ счётчика для входа с этого браузера в этот аккаунт: свой у знакомого браузера, общий у остальных. */
	byte[] throttleKey(HttpServletRequest request, EmailAddress email, Long userId) {
		return userId == null ? stranger(email)
				: nonce(request, userId).map(nonce -> protection.index("login-device:" + userId + ":" + nonce))
					.orElseGet(() -> stranger(email));
	}

	private byte[] stranger(EmailAddress email) {
		return protection.index("login:" + email.value());
	}

	/** Запомнить браузер после успешного входа. Действующую метку не меняем. */
	void remember(long userId, HttpServletRequest request, HttpServletResponse response) {
		if (nonce(request, userId).isPresent()) {
			return;
		}
		var bytes = new byte[16];
		RANDOM.nextBytes(bytes);
		var nonce = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
		var cookie = ResponseCookie.from(COOKIE, nonce + "." + signature(userId, nonce))
			.httpOnly(true)
			.secure(request.isSecure())
			.sameSite("Lax")
			.path("/api")
			.maxAge(KEPT)
			.build();
		response.addHeader("Set-Cookie", cookie.toString());
	}

	/** Случайное число из метки, если метка выдана этому аккаунту и подпись верна. */
	private Optional<String> nonce(HttpServletRequest request, long userId) {
		if (request.getCookies() == null) {
			return Optional.empty();
		}
		for (Cookie cookie : request.getCookies()) {
			if (!COOKIE.equals(cookie.getName())) {
				continue;
			}
			var parts = String.valueOf(cookie.getValue()).split("\\.");
			if (parts.length == 2 && parts[0].matches("[A-Za-z0-9_-]{22}") && MessageDigest
				.isEqual(signature(userId, parts[0]).getBytes(StandardCharsets.US_ASCII), parts[1].getBytes(StandardCharsets.US_ASCII))) {
				return Optional.of(parts[0]);
			}
		}
		return Optional.empty();
	}

	private String signature(long userId, String nonce) {
		return Base64.getUrlEncoder().withoutPadding().encodeToString(protection.index("device:" + userId + ":" + nonce));
	}

}
