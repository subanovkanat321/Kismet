package kg.kismet.shared;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.support.TransactionTemplate;

import kg.kismet.IntegrationTest;

@IntegrationTest
class TransactionLockTests {

	@Autowired
	TransactionLock locks;

	@Autowired
	TransactionTemplate transactions;

	/** Блокировка живёт до конца транзакции. Без транзакции она снялась бы сразу, поэтому такой вызов — ошибка. */
	@Test
	void lockOutsideTransactionIsRefused() {
		assertThatThrownBy(() -> locks.acquire("test:outside")).isInstanceOf(IllegalTransactionStateException.class);
	}

	/** Вторая транзакция с тем же ключом ждёт конца первой; с другим ключом — не ждёт. */
	@Test
	void sameKeyWaitsOtherKeyDoesNot() throws Exception {
		var worker = Executors.newFixedThreadPool(2);
		var sameKeyPassed = new CountDownLatch(1);
		var otherKeyPassed = new CountDownLatch(1);
		try {
			transactions.executeWithoutResult(tx -> {
				locks.acquire("test:queue");
				worker.submit(() -> transactions.executeWithoutResult(other -> {
					locks.acquire("test:queue");
					sameKeyPassed.countDown();
				}));
				worker.submit(() -> transactions.executeWithoutResult(other -> {
					locks.acquire("test:another");
					otherKeyPassed.countDown();
				}));
				assertThat(await(otherKeyPassed, 5_000)).isTrue();
				assertThat(await(sameKeyPassed, 500)).isFalse();
			});
			assertThat(await(sameKeyPassed, 5_000)).isTrue();
		}
		finally {
			worker.shutdown();
		}
	}

	private static boolean await(CountDownLatch latch, long millis) {
		try {
			return latch.await(millis, TimeUnit.MILLISECONDS);
		}
		catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			return false;
		}
	}

}
