package kg.kismet.notify.internal;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** Текст письма «В кабинете есть новости»: два языка, название сервиса, ссылка — или её отсутствие. */
class NewsLettersTests {

	@Test
	void russianLetterWithLink() {
		var letter = NewsLetters.of("Имя", "https://example.kg", "ru");

		assertThat(letter.subject()).isEqualTo("Имя: в кабинете есть новости");
		assertThat(letter.text()).isEqualTo("""
				Здравствуйте!

				В вашем кабинете на сайте Имя есть новое сообщение. Чтобы прочитать его, войдите на сайт.

				https://example.kg/inbox

				Подробностей в письме нет нарочно: они видны только после входа.

				Отключить такие письма можно на сайте: «Настройки» → «Письма».
				""");
	}

	@Test
	void kyrgyzLetterWithLink() {
		var letter = NewsLetters.of("Имя", "https://example.kg/", "ky");

		assertThat(letter.subject()).isEqualTo("Имя: кабинетте жаңылык бар");
		assertThat(letter.text()).isEqualTo("""
				Саламатсызбы!

				Имя сайтындагы кабинетиңизде жаңы билдирүү бар. Аны окуу үчүн сайтка кириңиз.

				https://example.kg/inbox

				Катта чоо-жайы атайын жазылган жок: алар сайтка киргенден кийин гана көрүнөт.

				Мындай каттарды сайттан өчүрсө болот: «Жөндөөлөр» → «Каттар».
				""");
	}

	/** Адрес сайта не задан — письмо обходится без ссылки и без пустого места на её месте. */
	@Test
	void letterWithoutSiteAddress() {
		for (var language : new String[] { "ru", "ky" }) {
			var text = NewsLetters.of("Имя", " ", language).text();

			assertThat(text).doesNotContain("inbox").doesNotContain("\n\n\n");
			assertThat(text.lines().filter(String::isBlank)).hasSize(3);
		}
	}

	/** Неизвестный язык и пустое значение — по-русски, как и в письмах с кодом. */
	@Test
	void unknownLanguageIsRussian() {
		assertThat(NewsLetters.of("Имя", "", "en").subject()).isEqualTo("Имя: в кабинете есть новости");
		assertThat(NewsLetters.of("Имя", "", null).subject()).isEqualTo("Имя: в кабинете есть новости");
	}

}
