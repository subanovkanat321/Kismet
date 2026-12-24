package kg.kismet.identity.internal;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Base64;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

import kg.kismet.IntegrationTest;
import kg.kismet.TestWorld;
import kg.kismet.shared.DataProtection;

/** С ключами не от этой базы приложение не запускается: иначе данные оказались бы под двумя ключами. */
@IntegrationTest
class KeyCheckTests {

	private static final String OTHER_KEY = Base64.getEncoder().encodeToString(new byte[32]);

	@Autowired
	TestWorld world;

	@Autowired
	UserRepository users;

	@Autowired
	DataProtection protection;

	@Autowired
	JdbcClient jdbc;

	@Autowired
	TransactionTemplate transactions;

	@Value("${kismet.crypto.data-key}")
	String dataKey;

	@Value("${kismet.crypto.index-key}")
	String indexKey;

	@Test
	void sameKeysPass() {
		world.participant();

		assertThatCode(() -> new KeyCheck(users, protection).afterSingletonsInstantiated()).doesNotThrowAnyException();
	}

	@Test
	void otherDataKeyStopsStartup() {
		world.participant();
		var wrong = new KeyCheck(users, new DataProtection(OTHER_KEY, indexKey));

		assertThatThrownBy(wrong::afterSingletonsInstantiated).isInstanceOf(IllegalStateException.class)
			.hasMessageContaining("KISMET_DATA_KEY")
			.hasMessageContaining("почта")
			.hasMessageNotContaining(OTHER_KEY);
	}

	/**
	 * База, созданная до входа по почте: почты нет ни у кого, и ключи сверяются по телефону.
	 * Изображается внутри транзакции, которая откатывается.
	 */
	@Test
	void databaseWithoutEmailsIsCheckedByPhone() {
		world.participant();

		transactions.executeWithoutResult(tx -> {
			try {
				jdbc.sql("update users set email_sealed = null, email_index = null").update();

				assertThatCode(() -> new KeyCheck(users, protection).afterSingletonsInstantiated()).doesNotThrowAnyException();
				assertThatThrownBy(new KeyCheck(users, new DataProtection(OTHER_KEY, indexKey))::afterSingletonsInstantiated)
					.isInstanceOf(IllegalStateException.class)
					.hasMessageContaining("KISMET_DATA_KEY")
					.hasMessageContaining("телефон");
				assertThatThrownBy(new KeyCheck(users, new DataProtection(dataKey, OTHER_KEY))::afterSingletonsInstantiated)
					.isInstanceOf(IllegalStateException.class)
					.hasMessageContaining("KISMET_INDEX_KEY")
					.hasMessageContaining("телефон");
			}
			finally {
				tx.setRollbackOnly();
			}
		});
	}

	@Test
	void otherIndexKeyStopsStartup() {
		world.participant();
		var wrong = new KeyCheck(users, new DataProtection(dataKey, OTHER_KEY));

		assertThatThrownBy(wrong::afterSingletonsInstantiated).isInstanceOf(IllegalStateException.class)
			.hasMessageContaining("KISMET_INDEX_KEY")
			.hasMessageNotContaining(OTHER_KEY);
	}

}
