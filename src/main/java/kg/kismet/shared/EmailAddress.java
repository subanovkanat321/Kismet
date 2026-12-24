package kg.kismet.shared;

import java.util.Locale;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Адрес почты в одном виде: без пробелов по краям, строчными буквами. По нему человек входит,
 * поэтому {@code Aibek@Mail.kg} и {@code aibek@mail.kg} — один и тот же адрес.
 * <p>
 * {@code toString()} намеренно скрывает адрес: если объект случайно попадёт в лог или в текст
 * ошибки, там будет {@code a***@mail.kg}. Сам адрес — только через {@link #value()}.
 */
public record EmailAddress(String value) {

	/** Длиннее адресов не бывает (RFC 5321). */
	private static final int MAX_LENGTH = 254;

	/**
	 * Латинские буквы, цифры и обычные знаки до «@», домен с точкой после. Адреса с русскими буквами
	 * ({@code почта@сайт.рф}) не принимаются: их доставляют не все почтовые серверы.
	 */
	private static final Pattern FORMAT = Pattern
		.compile("[a-z0-9._%+-]+@[a-z0-9]([a-z0-9-]*[a-z0-9])?(\\.[a-z0-9]([a-z0-9-]*[a-z0-9])?)+");

	public EmailAddress {
		if (value == null || value.length() > MAX_LENGTH || !FORMAT.matcher(value).matches()) {
			throw new IllegalArgumentException("Это не адрес почты");
		}
	}

	/** Разбирает то, что ввёл человек: {@code " Aibek@Mail.kg "} — тот же адрес, что {@code aibek@mail.kg}. */
	public static Optional<EmailAddress> parse(String raw) {
		if (raw == null) {
			return Optional.empty();
		}
		var text = raw.strip().toLowerCase(Locale.ROOT);
		return text.length() <= MAX_LENGTH && FORMAT.matcher(text).matches() ? Optional.of(new EmailAddress(text))
				: Optional.empty();
	}

	@Override
	public String toString() {
		return value.charAt(0) + "***" + value.substring(value.indexOf('@'));
	}

}
