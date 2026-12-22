package kg.kismet.shared;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class PhoneNumberTests {

	@Test
	void understandsLocalWaysToWriteNumber() {
		assertThat(PhoneNumber.parse("0700 12-34-56")).get().extracting(PhoneNumber::value).isEqualTo("+996700123456");
		assertThat(PhoneNumber.parse("996700123456")).get().extracting(PhoneNumber::value).isEqualTo("+996700123456");
		assertThat(PhoneNumber.parse("+996 (700) 123 456")).get().extracting(PhoneNumber::value).isEqualTo("+996700123456");
		assertThat(PhoneNumber.parse("+79161234567")).get().extracting(PhoneNumber::value).isEqualTo("+79161234567");
	}

	@Test
	void rejectsGarbage() {
		assertThat(PhoneNumber.parse("12345")).isEmpty();
		assertThat(PhoneNumber.parse("+996700abc456")).isEmpty();
		assertThat(PhoneNumber.parse(null)).isEmpty();
	}

	/** Номер, случайно попавший в лог или текст ошибки, не читается. */
	@Test
	void toStringHidesNumber() {
		assertThat(new PhoneNumber("+996700123456").toString()).isEqualTo("+996*******56").doesNotContain("700123");
	}

}
