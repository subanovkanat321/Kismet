package kg.kismet.identity.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;

import org.junit.jupiter.api.Test;

class TotpTests {

	/** Секрет из RFC 6238 («12345678901234567890») в base32. */
	private static final String RFC_SECRET = "GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ";

	/** Примеры из приложения B к RFC 6238 (последние 6 цифр). */
	@Test
	void matchesRfcTestVectors() {
		assertThat(Totp.code(RFC_SECRET, 59 / 30)).isEqualTo("287082");
		assertThat(Totp.code(RFC_SECRET, 1111111109L / 30)).isEqualTo("081804");
		assertThat(Totp.code(RFC_SECRET, 1234567890L / 30)).isEqualTo("005924");
	}

	@Test
	void acceptsNeighbourWindowsOnly() {
		var now = Instant.ofEpochSecond(1_800_000_000L);
		var current = Totp.code(RFC_SECRET, now.getEpochSecond() / 30);

		assertThat(Totp.matches(RFC_SECRET, current, now)).isTrue();
		assertThat(Totp.matches(RFC_SECRET, current, now.plusSeconds(30))).isTrue();
		assertThat(Totp.matches(RFC_SECRET, current, now.plusSeconds(90))).isFalse();
		assertThat(Totp.matches(RFC_SECRET, "12345", now)).isFalse();
		assertThat(Totp.matches(RFC_SECRET, null, now)).isFalse();
	}

	@Test
	void newSecretIsBase32AndWorks() {
		var secret = Totp.newSecret();

		assertThat(secret).matches("[A-Z2-7]{32}").isNotEqualTo(Totp.newSecret());
		assertThat(Totp.code(secret, 1)).matches("\\d{6}");
	}

}
