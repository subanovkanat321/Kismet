package kg.kismet.identity.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class CodeLettersTests {

	/**
	 * Название сервиса в письме — из настройки (brand.yaml), а не вписано в текст: сменить название —
	 * одна правка, и письма не останутся подписанными прежним.
	 */
	@ParameterizedTest
	@EnumSource(EmailCodes.Kind.class)
	void letterCarriesNameFromSettingsCodeAndLifetime(EmailCodes.Kind kind) {
		for (var language : List.of("ru", "ky")) {
			var letter = CodeLetters.of("Вдвоём", kind, language, "493817");

			assertThat(letter.subject()).as(language).startsWith("Вдвоём: ");
			assertThat(letter.text()).as(language)
				.contains("Вдвоём")
				.contains(": 493817\n")
				.containsPattern("15 (минут|мүнөт)")
				.doesNotContain("Kismet")
				// Не осталось неподставленных мест вида %1$s
				.doesNotContain("%");
		}
	}

}
