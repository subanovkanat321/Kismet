package kg.kismet.shared;

import java.util.Optional;

/**
 * Телефон в международном виде: {@code +996700123456}. {@code toString()} намеренно скрывает
 * номер: если объект случайно попадёт в лог или в текст ошибки, там будет {@code +996*******56}.
 * Сам номер — только через {@link #value()}.
 */
public record PhoneNumber(String value) {

	public PhoneNumber {
		if (value == null || !value.matches("\\+\\d{10,15}")) {
			throw new IllegalArgumentException("Телефон не в международном виде");
		}
	}

	/**
	 * Разбирает то, что ввёл человек: {@code 0700 12-34-56}, {@code 996700123456}, {@code +996 700 123 456}.
	 * Номер без кода страны считается киргизским.
	 */
	public static Optional<PhoneNumber> parse(String raw) {
		if (raw == null) {
			return Optional.empty();
		}
		var text = raw.replaceAll("[\\s()\\-]", "");
		if (text.matches("0\\d{9}")) {
			text = "+996" + text.substring(1);
		}
		else if (text.matches("996\\d{9}")) {
			text = "+" + text;
		}
		return text.matches("\\+\\d{10,15}") ? Optional.of(new PhoneNumber(text)) : Optional.empty();
	}

	@Override
	public String toString() {
		return value.substring(0, 4) + "*".repeat(value.length() - 6) + value.substring(value.length() - 2);
	}

}
