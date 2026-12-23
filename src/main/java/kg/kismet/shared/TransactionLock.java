package kg.kismet.shared;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Очередь по ключу внутри базы: вторая транзакция с тем же ключом ждёт, пока закончится первая.
 * <p>
 * Нужна там, где код сначала читает («сколько уже есть?»), а потом пишет. Без очереди два
 * одновременных запроса оба прочитают старое число и оба запишут — предел обойдён. Строку для
 * обычной блокировки ({@code select ... for update}) в таких местах взять негде: её ещё нет.
 * <p>
 * В PostgreSQL это advisory lock: блокируется не строка, а условное число — хеш ключа. Снимается
 * сама в конце транзакции, поэтому без транзакции вызов запрещён ({@code MANDATORY}): блокировка
 * снялась бы сразу и молча ничего не защитила.
 */
@Component
public class TransactionLock {

	private final JdbcClient jdbc;

	TransactionLock(JdbcClient jdbc) {
		this.jdbc = jdbc;
	}

	/** @param key что стоит в очереди, например {@code interests:42}; у разных задач — разные приставки */
	@Transactional(propagation = Propagation.MANDATORY)
	public void acquire(String key) {
		jdbc.sql("select pg_advisory_xact_lock(hashtextextended(:key, 0))").param("key", key).query((rs, n) -> 0).list();
	}

}
