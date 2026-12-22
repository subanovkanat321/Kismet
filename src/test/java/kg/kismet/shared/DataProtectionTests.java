package kg.kismet.shared;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Base64;

import org.junit.jupiter.api.Test;

class DataProtectionTests {

	private static final String KEY_A = Base64.getEncoder().encodeToString("a".repeat(32).getBytes());

	private static final String KEY_B = Base64.getEncoder().encodeToString("b".repeat(32).getBytes());

	private final DataProtection protection = new DataProtection(KEY_A, KEY_B);

	@Test
	void sealedValueOpensOnlyInItsOwnPlace() {
		var sealed = protection.seal("+996700123456", "users.phone");

		assertThat(sealed).doesNotContain("996700");
		assertThat(protection.open(sealed, "users.phone")).isEqualTo("+996700123456");
		// Строка, переписанная в другую колонку или чужую запись, не расшифруется
		assertThatThrownBy(() -> protection.open(sealed, "profiles.health:7")).isInstanceOf(IllegalStateException.class);
	}

	@Test
	void sameValueGivesDifferentCiphertextButSameIndex() {
		assertThat(protection.seal("x", "c")).isNotEqualTo(protection.seal("x", "c"));
		assertThat(protection.index("+996700123456")).isEqualTo(protection.index("+996700123456"))
			.isNotEqualTo(protection.index("+996700123457"));
	}

	@Test
	void otherKeyCannotOpenAndTamperingIsNoticed() {
		var sealed = protection.seal("secret", "c");

		assertThatThrownBy(() -> new DataProtection(KEY_B, KEY_B).open(sealed, "c")).isInstanceOf(IllegalStateException.class);
		var tampered = sealed.substring(0, sealed.length() - 2) + (sealed.endsWith("AA") ? "BB" : "AA");
		assertThatThrownBy(() -> protection.open(tampered, "c")).isInstanceOf(IllegalStateException.class);
		// Отпечаток с другим ключом — другой: украденная база без ключа не даёт подобрать номер
		assertThat(new DataProtection(KEY_A, KEY_A).index("x")).isNotEqualTo(protection.index("x"));
	}

	/** Без ключа приложение не стартует; значение ключа в текст ошибки не попадает. */
	@Test
	void refusesToStartWithoutProperKey() {
		assertThatThrownBy(() -> new DataProtection("", KEY_B)).hasMessageContaining("KISMET_DATA_KEY");
		assertThatThrownBy(() -> new DataProtection(KEY_A, "c2hvcnQ=")).hasMessageContaining("KISMET_INDEX_KEY")
			.hasMessageNotContaining("c2hvcnQ=");
	}

}
