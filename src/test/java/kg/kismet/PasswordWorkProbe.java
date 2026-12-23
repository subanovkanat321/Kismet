package kg.kismet;

import java.util.concurrent.atomic.AtomicInteger;

import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Счётчик для тестов: сколько раз пароль или код хешировали либо сверяли (bcrypt) и сколько из них —
 * внутри транзакции. Сам расчёт не меняет: оборачивает настоящий {@link PasswordEncoder} приложения.
 * <p>
 * bcrypt — десятая доля секунды работы процессора. Если считать его внутри транзакции, запрос всё это
 * время держит соединение с базой, а их в пуле немного. На адресах, открытых без входа, этим можно
 * остановить сайт. Тест не может надёжно поймать «соединение занято 0,1 с», зато может спросить,
 * шла ли в момент расчёта транзакция.
 */
public class PasswordWorkProbe implements BeanPostProcessor {

	private final AtomicInteger total = new AtomicInteger();

	private final AtomicInteger insideTransaction = new AtomicInteger();

	/** Сколько раз считали bcrypt с запуска тестов. */
	public int total() {
		return total.get();
	}

	/** Сколько из них — пока шла транзакция. */
	public int insideTransaction() {
		return insideTransaction.get();
	}

	@Override
	public Object postProcessAfterInitialization(Object bean, String beanName) {
		return bean instanceof PasswordEncoder encoder ? new Counting(encoder) : bean;
	}

	private void count() {
		total.incrementAndGet();
		if (TransactionSynchronizationManager.isActualTransactionActive()) {
			insideTransaction.incrementAndGet();
		}
	}

	private final class Counting implements PasswordEncoder {

		private final PasswordEncoder real;

		Counting(PasswordEncoder real) {
			this.real = real;
		}

		@Override
		public String encode(CharSequence rawPassword) {
			count();
			return real.encode(rawPassword);
		}

		@Override
		public boolean matches(CharSequence rawPassword, String encodedPassword) {
			count();
			return real.matches(rawPassword, encodedPassword);
		}

		@Override
		public boolean upgradeEncoding(String encodedPassword) {
			return real.upgradeEncoding(encodedPassword);
		}

	}

}
