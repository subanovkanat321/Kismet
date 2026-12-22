package kg.kismet.profile.internal;

import java.util.regex.Pattern;

/**
 * Убирает контакты из свободного текста анкеты: телефон, ник, ссылку. По ТЗ люди знакомятся
 * только через менеджера, поэтому оставить контакт в поле «О себе» нельзя.
 * Это защита от простых случаев; хитрую запись («ноль семьсот…») ловит менеджер при проверке.
 */
final class ContactScrubber {

	private static final String MASK = "***";

	private static final Pattern[] PATTERNS = {
			// Почта целиком — раньше остальных, иначе от неё останется имя до «@»
			Pattern.compile("[\\w.+-]+@[\\w-]+(?:\\.[\\w-]+)+"),
			// Ссылки и адреса сайтов, мессенджеры
			Pattern.compile("(?i)\\b(?:https?://|www\\.)\\S+"),
			Pattern.compile("(?i)\\b[\\w-]+\\.(?:com|kg|ru|me|org|net|io)\\b(?:/\\S*)?"),
			// Ник: @name
			Pattern.compile("@[\\w.]{3,}"),
			// Телефон: 7 и больше цифр, между ними пробелы, скобки, дефисы
			Pattern.compile("\\+?\\d(?:[\\s().-]*\\d){6,}"), };

	private ContactScrubber() {
	}

	record Result(String text, boolean found) {
	}

	static Result scrub(String text) {
		if (text == null) {
			return new Result(null, false);
		}
		var clean = text;
		for (var pattern : PATTERNS) {
			clean = pattern.matcher(clean).replaceAll(MASK);
		}
		return new Result(clean, !clean.equals(text));
	}

}
