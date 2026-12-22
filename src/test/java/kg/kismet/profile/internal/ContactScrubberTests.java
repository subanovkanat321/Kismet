package kg.kismet.profile.internal;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class ContactScrubberTests {

	@ParameterizedTest
	@ValueSource(strings = { "Пишите 0700 12-34-56", "мой номер +996 (700) 123 456", "инста @aizhana_kg",
			"t.me/aizhana", "https://wa.me/996700123456", "почта aizhana@mail.ru", "сайт www.example.kg/me" })
	void hidesContacts(String text) {
		var result = ContactScrubber.scrub(text);

		assertThat(result.found()).isTrue();
		assertThat(result.text()).contains("***").doesNotContain("700").doesNotContain("aizhana").doesNotContain("example");
	}

	@ParameterizedTest
	@ValueSource(strings = { "Мне 27 лет, рост 172 см.", "Работаю с 2019 года, люблю горы и книги.",
			"Окончил школу №61 в 2015 году." })
	void keepsOrdinaryText(String text) {
		var result = ContactScrubber.scrub(text);

		assertThat(result.found()).isFalse();
		assertThat(result.text()).isEqualTo(text);
	}

}
