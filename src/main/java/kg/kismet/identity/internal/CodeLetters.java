package kg.kismet.identity.internal;

/**
 * Тексты писем с кодом. Письмо собирает сервер — сайта у человека перед глазами в этот момент нет, —
 * поэтому тексты на двух языках лежат здесь, а не во фронте.
 * <p>
 * Текст сверен с кодом: срок действия подставляется из {@link EmailCodes#VALID_FOR}, а «без кода
 * аккаунт не создаётся» и «пароль останется прежним» — то, что на самом деле происходит.
 */
final class CodeLetters {

	record Letter(String subject, String text) {
	}

	private CodeLetters() {
	}

	/** @param language {@code ky} — письмо на кыргызском, всё остальное — на русском */
	static Letter of(EmailCodes.Kind kind, String language, String code) {
		long minutes = EmailCodes.VALID_FOR.toMinutes();
		boolean kyrgyz = "ky".equals(language);
		return switch (kind) {
			case REGISTRATION -> kyrgyz ? new Letter("Kismet: ырастоо коду", """
					Саламатсызбы!

					Ырастоо кодуңуз: %s

					Каттоону аяктоо үчүн аны Kismet сайтына киргизиңиз. Код %d мүнөт жарактуу.

					Эгер Kismet сайтына катталбаган болсоңуз, эч нерсе кылуунун кереги жок: бул кодсуз аккаунт түзүлбөйт.
					""".formatted(code, minutes)) : new Letter("Kismet: код подтверждения", """
					Здравствуйте!

					Ваш код подтверждения: %s

					Введите его на сайте Kismet, чтобы закончить регистрацию. Код действует %d минут.

					Если вы не регистрировались на Kismet, ничего делать не нужно: без этого кода аккаунт не создаётся.
					""".formatted(code, minutes));
			case PASSWORD_RESET -> kyrgyz ? new Letter("Kismet: сырсөздү алмаштыруу коду", """
					Саламатсызбы!

					Сырсөздү алмаштыруу коду: %s

					Аны Kismet сайтына жаңы сырсөз менен кошо киргизиңиз. Код %d мүнөт жарактуу.

					Эгер сырсөздү алмаштырууну сурабаган болсоңуз, эч нерсе кылуунун кереги жок: сырсөз мурункудай калат.
					""".formatted(code, minutes)) : new Letter("Kismet: код для смены пароля", """
					Здравствуйте!

					Код для смены пароля: %s

					Введите его на сайте Kismet вместе с новым паролем. Код действует %d минут.

					Если вы не просили сменить пароль, ничего делать не нужно: пароль останется прежним.
					""".formatted(code, minutes));
		};
	}

}
