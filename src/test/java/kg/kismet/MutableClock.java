package kg.kismet;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;

/** Часы для тестов, которые можно перевести вперёд. */
public class MutableClock extends Clock {

	/**
	 * volatile: тест переводит часы в своём потоке, а читают их ещё и фоновые потоки приложения
	 * (задачи по расписанию, обработчики событий). Без volatile они могли бы не увидеть новое время.
	 */
	private volatile Instant now;

	private final ZoneId zone;

	public MutableClock(Instant now, ZoneId zone) {
		this.now = now;
		this.zone = zone;
	}

	public void advance(Duration duration) {
		now = now.plus(duration);
	}

	@Override
	public Instant instant() {
		return now;
	}

	@Override
	public ZoneId getZone() {
		return zone;
	}

	@Override
	public Clock withZone(ZoneId zone) {
		return new MutableClock(now, zone);
	}

}
