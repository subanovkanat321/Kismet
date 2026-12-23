package kg.kismet.identity.internal;

import java.time.Clock;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.Optional;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Задержка после неудачных входов. Пять ошибок подряд проходят свободно, дальше — задержка 30 с,
 * которая с каждой ошибкой удваивается, но не дольше 15 минут. Через сутки без ошибок счётчик
 * забывается.
 * <p>
 * Счётчик ведётся не в строке аккаунта, а по ключу — отпечатку телефона (см. {@link Devices}).
 * Поэтому он одинаково работает для номера, которого на сайте нет: по ответу «подождите» нельзя
 * узнать, зарегистрирован ли номер.
 */
@Component
class LoginThrottle {

	static final int FREE_FAILURES = 5;

	static final Duration FIRST_DELAY = Duration.ofSeconds(30);

	static final Duration MAX_DELAY = Duration.ofMinutes(15);

	static final Duration FORGET_AFTER = Duration.ofDays(1);

	private final JdbcClient jdbc;

	private final Clock clock;

	LoginThrottle(JdbcClient jdbc, Clock clock) {
		this.jdbc = jdbc;
		this.clock = clock;
	}

	/** Сколько ещё ждать; пусто — входить можно. */
	Optional<Duration> lockedFor(byte[] key, OffsetDateTime now) {
		return jdbc.sql("select locked_until from login_throttle where key = :key and locked_until > :now")
			.param("key", key)
			.param("now", now)
			.query(OffsetDateTime.class)
			.optional()
			.map(until -> Duration.between(now, until));
	}

	/**
	 * Неудачный вход. Счётчик и срок задержки меняются одним запросом: два одновременных запроса
	 * не потеряют попытку. Степень двойки ограничена: без этого после тысячи ошибок число
	 * переполнялось, и вместо задержки сервер отвечал ошибкой.
	 */
	void failed(byte[] key, OffsetDateTime now) {
		jdbc.sql("""
				insert into login_throttle as t (key, failed, updated_at) values (:key, 1, :now)
				on conflict (key) do update set
				    failed = case when t.updated_at < :stale then 1 else t.failed + 1 end,
				    locked_until = case when t.updated_at >= :stale and t.failed + 1 >= :free
				        then :now + make_interval(secs => least(:max, :first * power(2, least(t.failed + 1 - :free, 10)))) end,
				    updated_at = :now""")
			.param("key", key)
			.param("now", now)
			.param("stale", now.minus(FORGET_AFTER))
			.param("free", FREE_FAILURES)
			.param("first", FIRST_DELAY.toSeconds())
			.param("max", MAX_DELAY.toSeconds())
			.update();
	}

	void succeeded(byte[] key) {
		jdbc.sql("delete from login_throttle where key = :key").param("key", key).update();
	}

	/** Раз в час: убрать счётчики, по которым сутки не было ошибок. */
	@Scheduled(fixedDelay = 3_600_000, initialDelay = 120_000)
	void forget() {
		var now = OffsetDateTime.now(clock);
		jdbc.sql("delete from login_throttle where updated_at < :stale and (locked_until is null or locked_until < :now)")
			.param("stale", now.minus(FORGET_AFTER))
			.param("now", now)
			.update();
	}

}
